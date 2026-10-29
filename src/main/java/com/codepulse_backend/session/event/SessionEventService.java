package com.codepulse_backend.session.event;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Slf4j
@Service
public class SessionEventService {

    // 60 minutes timeout for exam sessions
    private static final long SSE_TIMEOUT_MS = 60 * 60 * 1000L;

    private final Map<UUID, List<SseEmitter>> sessionEmitters = new ConcurrentHashMap<>();

    public SseEmitter subscribe(UUID sessionId, UUID userId) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);

        sessionEmitters.computeIfAbsent(sessionId, k -> new CopyOnWriteArrayList<>()).add(emitter);

        Runnable cleanup = () -> removeEmitter(sessionId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());

        // Send immediate handshake
        try {
            emitter.send(SseEmitter.event()
                    .name("CONNECTED")
                    .data(Map.of(
                            "type", "CONNECTED",
                            "sessionId", sessionId.toString(),
                            "timestamp", Instant.now().toString()
                    )));
        } catch (IOException e) {
            log.warn("Failed to send initial SSE handshake for session {}", sessionId, e);
            cleanup.run();
        }

        return emitter;
    }

    public void publishQuestionChanged(UUID sessionId, UUID oldQuestionId, UUID newQuestionId) {
        List<SseEmitter> emitters = sessionEmitters.get(sessionId);
        if (emitters == null || emitters.isEmpty()) {
            log.debug("No active SSE listeners for session {}", sessionId);
            return;
        }

        Map<String, Object> payload = Map.of(
                "type", "QUESTION_CHANGED",
                "sessionId", sessionId.toString(),
                "oldQuestionId", oldQuestionId.toString(),
                "newQuestionId", newQuestionId.toString(),
                "timestamp", Instant.now().toString()
        );

        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .name("QUESTION_CHANGED")
                        .data(payload));
            } catch (Exception e) {
                log.warn("Error sending QUESTION_CHANGED SSE to session {}, cleaning up", sessionId, e);
                removeEmitter(sessionId, emitter);
            }
        }
    }

    private void removeEmitter(UUID sessionId, SseEmitter emitter) {
        List<SseEmitter> emitters = sessionEmitters.get(sessionId);
        if (emitters != null) {
            emitters.remove(emitter);
            if (emitters.isEmpty()) {
                sessionEmitters.remove(sessionId);
            }
        }
    }

    /** Keep connections alive through idle timeouts in proxies/load balancers */
    @Scheduled(fixedRate = 25000)
    public void sendHeartbeat() {
        for (Map.Entry<UUID, List<SseEmitter>> entry : sessionEmitters.entrySet()) {
            UUID sessionId = entry.getKey();
            for (SseEmitter emitter : entry.getValue()) {
                try {
                    emitter.send(SseEmitter.event().comment("ping"));
                } catch (Exception e) {
                    removeEmitter(sessionId, emitter);
                }
            }
        }
    }
}

