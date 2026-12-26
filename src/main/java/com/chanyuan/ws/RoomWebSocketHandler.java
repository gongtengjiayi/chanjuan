package com.chanyuan.ws;

import com.chanyuan.service.RealtimeHub;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.Map;

@Component
public class RoomWebSocketHandler extends TextWebSocketHandler {
    private static final Logger log = LoggerFactory.getLogger(RoomWebSocketHandler.class);
    private final RealtimeHub hub;
    private final ObjectMapper mapper;

    public RoomWebSocketHandler(RealtimeHub hub, ObjectMapper mapper) {
        this.hub = hub;
        this.mapper = mapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        hub.onOpen(session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> msg = mapper.readValue(message.getPayload(), Map.class);
            hub.onMessage(session, msg);
        } catch (Exception e) {
            log.debug("忽略非法消息：{}", e.getMessage());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        // 主动退出、正常关闭立即冻结；没有正常关闭帧（掉网/进程被杀等）时给房间宽限
        int code = status == null ? CloseStatus.NO_STATUS_CODE.getCode() : status.getCode();
        boolean intentional = code == CloseStatus.NORMAL.getCode()
                || code == CloseStatus.NO_STATUS_CODE.getCode();
        hub.onClose(session, intentional);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("连接异常 {}：{}", session.getId(), exception.getMessage());
        hub.onClose(session, false);
    }
}
