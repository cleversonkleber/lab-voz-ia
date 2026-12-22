# Laboratório Local de Voz & IA: Asterisk PBX + Spring Boot (Spring AI)

Este repositório documenta e implementa um laboratório local isolado de telefonia IP (VoIP/SIP) integrado em tempo real a um pipeline de Inteligência Artificial Conversacional 100% _on-premise_ (STT, LLM e TTS).

O projeto simula uma arquitetura moderna de **URA Cognitiva / BYO-AI (Bring Your Own AI)** para Contact Center, conectando um softphone SIP ao **Asterisk PBX** e enviando o fluxo bruto de áudio PCM via **AudioSocket TCP** para uma aplicação reativa em **Java / Spring Boot**.

---

## Arquitetura do Sistema

```markdown
[Softphone Celular / Desktop (Ramal 1002)]
│ SIP (UDP 5060) + RTP (UDP 10000-20000, ulaw/alaw)
▼
[Asterisk PBX - Container lab-asterisk (network_mode: host)]
│ Dialplan extensão 500 ──► AudioSocket TCP (localhost:9092)
▼
[Aplicação Spring Boot - asteriskia]
├── 1. AudioSocketSession (VAD por RMS + Watchdog 750ms + Pacer 20ms)
├── 2. VoiceAgentService ──► Faster-Whisper STT (HTTP :8001/v1)
├── 3. VoiceAgentService ──► Ollama LLM qwen2.5:1.5b (HTTP :11434)
│ └── Tool Calling (opcional) ──► AsteriskAriClient (HTTP :8088)
└── 4. VoiceAgentService ──► Piper TTS pt_BR-faber-medium (HTTP :8002/v1)
```

---

## Stack Tecnológica e Componentes

| Camada                            | Tecnologia / Modelo                            | Porta / Protocolo                         | Função                                                                |
| --------------------------------- | ---------------------------------------------- | ----------------------------------------- | --------------------------------------------------------------------- |
| **PABX VoIP**                     | Asterisk (`lab-asterisk`)                      | `5060/udp`, `10000-20000/udp`, `9092/tcp` | Sinalização SIP/PJSIP, mídia RTP e ponte TCP AudioSocket              |
| **Backend & DSP**                 | Java 21+ / Spring Boot / Reactor Netty         | `9092/tcp`                                | Framing binário AudioSocket, VAD, Pacer 20ms e orquestração Spring AI |
| **STT (Voz $\rightarrow$ Texto)** | `Systran/faster-whisper-base`                  | `8001/tcp` (OpenAI API)                   | Transcrição local de áudio 8 kHz em português (`pt`)                  |
| **LLM (Cérebro)**                 | Ollama (`qwen2.5:1.5b`)                        | `11434/tcp`                               | Compreensão de intenção, geração de respostas curtas e _Tool Calling_ |
| **TTS (Texto $\rightarrow$ Voz)** | Piper / OpenedAI-Speech (`pt_BR-faber-medium`) | `8002/tcp` (OpenAI API)                   | Síntese neural de voz em português brasileiro                         |

---

## Estrutura das Classes Java (`com.br.asteriskia`)

- **`audio/AudioSocketSession.java`**: Gerencia a sessão TCP de cada chamada ativa:
- **Pacer (20 ms):** Envia continuamente pacotes PCM de `320 bytes` (ou frames de silêncio `0x10`) ao Asterisk para evitar _timeout_ de mídia.
- **VAD (Voice Activity Detection):** Monitora energia **RMS** (`SILENCE_THRESHOLD = 450.0`), acumula fala mínima (`MIN_SPEECH_BYTES = 16000`) e utiliza um _watchdog_ (`ScheduledExecutorService` de `750 ms`) para encerrar o turno mesmo quando o softphone ativa DTX (_Discontinuous Transmission_) e interrompe pacotes RTP no silêncio.
- **Execução Assíncrona:** Despacha o processamento pesado de IA para `Schedulers.boundedElastic()`, mantendo o _event loop_ de rede livre.

- **`audio/AudioUtils.java`**: Funções de Processamento Digital de Sinais (DSP) — cálculo de energia RMS, encapsulamento PCM 8 kHz mono em cabeçalho RIFF/WAVE de 44 bytes para o Whisper e _downsampling_ de `22.050 Hz` (saída do Piper) para `8.000 Hz` (padrão telefônico).
- **`VoiceAgentService.java`**: Orquestra o turno conversacional via **Spring AI** (STT $\rightarrow$ ChatClient/Ollama $\rightarrow$ TTS).
- **`AsteriskAriClient.java`**: Cliente reativo (`WebClient`) para a **Asterisk REST Interface (ARI)** na porta `8088`, preparado para realizar transbordo assistido para filas humanas via _Tool Calling_.

---

## Passo a Passo para Subir o Laboratório

### 1. Pré-requisitos

- Linux (testado no **Fedora**) com **Docker** e **Docker Compose** instalados.
- **JDK 21+** e **Maven** instalados no host.
- Um softphone SIP instalado no celular ou desktop (ex.: **Linphone** ou **Zoiper**) conectado na **mesma rede Wi-Fi** do host.

### 2. Liberar Portas no Firewall (Fedora / `firewalld`)

Libere a sinalização SIP e a faixa de mídia RTP no host para permitir o tráfego de voz do celular:

```bash
sudo firewall-cmd --add-port=5060/udp --permanent
sudo firewall-cmd --add-port=10000-20000/udp --permanent
sudo firewall-cmd --reload
```

### 3. Subir os Containers Docker

Na raiz do projeto (`~/area_dev/lab-voz-ia`), inicie os serviços:

```bash
docker compose up -d

```

> **Nota sobre DNS no Ollama:** Caso o container `lab-ollama` apresente erro de resolução DNS ao baixar modelos no Fedora (`lookup registry.ollama.ai on 127.0.0.11:53: server misbehaving`), mantenha `dns: [8.8.8.8, 1.1.1.1]` configurado no serviço `ollama` do `docker-compose.yml`.

### 4. Baixar o Modelo LLM no Ollama

Faça o _pull_ do modelo leve `qwen2.5:1.5b` (otimizado para baixa latência em CPU e suporte a português):

```bash
docker exec lab-ollama ollama pull qwen2.5:1.5b
docker exec lab-ollama ollama list

```

### 5. Configurar a Voz em Português no Piper TTS (`lab-piper-tts`)

Garanta que os arquivos `pt_BR-faber-medium.onnx` e `pt_BR-faber-medium.onnx.json` estejam em `/app/voices/` dentro do container `lab-piper-tts` e registrados sob `tts-1:` em `/app/config/voice_to_speaker.yaml`:

```yaml
tts-1:
  pt_BR-faber-medium:
    model: voices/pt_BR-faber-medium.onnx
    speaker:
```

Reinicie o container e valide o endpoint HTTP (`Status: 200`):

```bash
docker restart lab-piper-tts && sleep 2
curl -s -o /dev/null -w "HTTP %{http_code}\n" -X POST http://localhost:8002/v1/audio/speech \
  -H "Content-Type: application/json" \
  -d '{"model":"tts-1","input":"Teste de voz concluído.","voice":"pt_BR-faber-medium"}'

```

### 6. Validar Configuração PJSIP do Ramal (`asterisk/pjsip.conf`)

Para que o áudio RTP passe obrigatoriamente pelo Asterisk e entre no túnel AudioSocket sem ficar mudo (`Pico RMS: 0,0`), o endpoint `[1002]` deve conter as diretivas de ancoragem de mídia e NAT:

```ini
[1002]
type=endpoint
context=lab-interno
disallow=all
allow=ulaw,alaw
auth=1002-auth
aors=1002
direct_media=no
rtp_symmetric=yes
force_rport=yes
rewrite_contact=yes

https://docs.asterisk.org/Latest_API/API_Documentation/Module_Configuration/res_pjsip/
```

Recarregue o módulo PJSIP caso faça alterações:

```bash
docker exec lab-asterisk asterisk -rx "module reload res_pjsip.so"

```

### 7. Iniciar a Aplicação Spring Boot

Inicie o backend Java que escuta o AudioSocket na porta `9092`:

```bash
mvn spring-boot:run

```

### 8. Configurar o Softphone e Testar a Chamada

1. Descubra o IP local do host na rede Wi-Fi:

```bash
ip -4 addr show | grep -oP '(?<=inet\s)\d+(\.\d+){3}' | grep -v '^127\.'

```

2. No softphone do celular (Linphone/Zoiper), configure a conta SIP:

- **Usuário:** `1002`
- **Senha:** `senha1002`
- **Servidor / Host:** `<IP_DO_HOST>:5060` (Transporte UDP)
- **Codecs habilitados:** `PCMU (ulaw)` e `PCMA (alaw)`

3. Confirme o registro no Asterisk:

```bash
docker exec lab-asterisk asterisk -rx "pjsip show contacts"

```

4. Disque **`500`**, aguarde a conexão e fale uma pergunta após o atendimento.

---

## Troubleshooting Rápido

- **Falha de registro SIP no celular:** Verifique se o celular está na mesma rede Wi-Fi, se o IP do host não mudou no roteador e se `lab-asterisk` está escutando na porta `5060/udp` (`sudo ss -ulnp | grep 5060`).
- **Chamada conecta mas `Pico RMS no último 1s: 0,0`:** Confirme se `direct_media=no` e `rtp_symmetric=yes` estão ativos no endpoint (`docker exec lab-asterisk asterisk -rx "pjsip show endpoint 1002"`) e se a faixa `10000-20000/udp` está liberada no firewall.
- **Dicção robótica ou leitura estranha de números:** Ajuste o _System Prompt_ no `VoiceAgentService.java` para instruir o LLM a escrever números, horários e siglas por extenso e sem formatação Markdown (`**`, listas ou símbolos), ou aplique um filtro passa-baixa antes da decimação em `AudioUtils.downsample22kTo8k`.

---

## Referências Técnicas

- **Asterisk AudioSocket:** [Asterisk Documentation - AudioSocket](https://docs.asterisk.org/Configuration/Channel-Drivers/AudioSocket/)
- **Asterisk PJSIP:** [Configuring res_pjsip](https://docs.asterisk.org/Configuration/Channel-Drivers/SIP/Configuring-res_pjsip/)
- **Asterisk REST Interface (ARI):** [Asterisk ARI Documentation](https://docs.asterisk.org/Configuration/Interfaces/Asterisk-REST-Interface-ARI/)
- **Spring AI (Ollama & Audio APIs):** [Spring AI Reference Documentation](https://docs.spring.io/spring-ai/reference/)
- **Faster-Whisper (STT):** [SYSTRAN/faster-whisper](https://github.com/SYSTRAN/faster-whisper)
- **Piper TTS & OpenedAI-Speech:** [rhasspy/piper](https://github.com/rhasspy/piper) | [matatonic/openedai-speech](https://github.com/matatonic/openedai-speech)
