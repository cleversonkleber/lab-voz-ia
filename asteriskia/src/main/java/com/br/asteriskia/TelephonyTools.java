package com.br.asteriskia;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

@Component
public class TelephonyTools {

    private final AsteriskAriClient ariClient;

    public TelephonyTools(AsteriskAriClient ariClient) {
        this.ariClient = ariClient;
    }

    @Tool(description = "Transfere a chamada atual para a fila de Vendas ou Suporte Técnico.")
    public String transferirAtendimento(
            @ToolParam(description = "ID da chamada ativa") String callId,
            @ToolParam(description = "Fila de destino: VENDAS ou SUPORTE") String fila,
            @ToolParam(description = "Resumo curto do motivo do contato") String resumo) {

        ariClient.redirectChannelToQueue(callId, fila, resumo);
        return "Transferência iniciada para " + fila;
    }
}