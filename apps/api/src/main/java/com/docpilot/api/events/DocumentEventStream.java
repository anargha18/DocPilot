package com.docpilot.api.events;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Server-Sent Event subscriptions per document (Phase 4, F-05). The client opens
 * {@code GET /api/v1/documents/{id}/events} and receives every status change of the document and its
 * communications, wherever it happened (API or worker), without polling.
 * Subscriptions live in this API instance's memory; every instance receives every status event (see
 * {@link PipelineEventListener}), so a client may be connected to any instance.
 */
@Slf4j
@Component
public class DocumentEventStream {

    private final Map<UUID, Set<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final Duration timeout;

    public DocumentEventStream(@Value("${docpilot.sse.timeout:PT30M}") Duration timeout) {
        this.timeout = timeout;
    }

    /** Registers a subscriber and sends the initial snapshot event. */
    public SseEmitter subscribe(UUID documentId, Object snapshot) {
        SseEmitter emitter = new SseEmitter(timeout.toMillis());
        Set<SseEmitter> emitters = subscribers.computeIfAbsent(documentId, id -> new CopyOnWriteArraySet<>());
        emitters.add(emitter);
        Runnable remove = () -> remove(documentId, emitter);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(error -> remove.run());
        send(documentId, emitter, "snapshot", null, snapshot);
        return emitter;
    }

    /** Sends one event to every subscriber of the document. */
    public void publish(UUID documentId, String eventName, String eventId, Object data) {
        Set<SseEmitter> emitters = subscribers.get(documentId);
        if (emitters == null) {
            return;
        }
        for (SseEmitter emitter : emitters) {
            send(documentId, emitter, eventName, eventId, data);
        }
    }

    public int subscriberCount(UUID documentId) {
        Set<SseEmitter> emitters = subscribers.get(documentId);
        return emitters != null ? emitters.size() : 0;
    }

    /** Comment lines keep idle connections open through proxies and detect closed clients. */
    @Scheduled(fixedDelayString = "${docpilot.sse.heartbeat-ms:15000}")
    public void heartbeat() {
        subscribers.forEach((documentId, emitters) -> emitters.forEach(emitter -> {
            try {
                emitter.send(SseEmitter.event().comment("heartbeat"));
            } catch (IOException | IllegalStateException e) {
                remove(documentId, emitter);
            }
        }));
    }

    private void send(UUID documentId, SseEmitter emitter, String eventName, String eventId, Object data) {
        try {
            SseEmitter.SseEventBuilder event = SseEmitter.event().name(eventName).data(data, MediaType.APPLICATION_JSON);
            if (eventId != null) {
                event.id(eventId);
            }
            emitter.send(event);
        } catch (IOException | IllegalStateException e) {
            log.debug("Dropping SSE subscriber of document [{}]: {}", documentId, e.getMessage());
            remove(documentId, emitter);
        }
    }

    private void remove(UUID documentId, SseEmitter emitter) {
        subscribers.computeIfPresent(documentId, (id, emitters) -> {
            emitters.remove(emitter);
            return emitters.isEmpty() ? null : emitters;
        });
    }
}
