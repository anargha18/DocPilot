package com.docpilot.ai;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.AdvisorParams;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.template.NoOpTemplateRenderer;

import java.math.BigDecimal;
import java.util.concurrent.TimeUnit;

/**
 * The one place where the application calls a chat model (ADR-0011).
 *
 * <ul>
 *   <li>Structured output: the answer is parsed into a record; with OpenAI the JSON schema is sent natively
 *       ({@code response_format: json_schema}), so there is no free-text parsing (F-19).</li>
 *   <li>Prompts come from {@link com.docpilot.ai.prompt.PromptCatalog} and are rendered before the call; the chat
 *       client's own template step is switched off, so braces in document text are never interpreted.</li>
 *   <li>Every call, successful or not, is recorded through {@link AiInvocationRecorder} with model, prompt version,
 *       tokens, latency and cost, and counted in Micrometer ({@code docpilot.ai.*}).</li>
 *   <li>No retry here: in the worker the Kafka error handler retries the record (F-09); the OpenAI client's own
 *       retries are switched off ({@code spring.ai.openai.max-retries: 0}).</li>
 * </ul>
 */
@Slf4j
public class AiGateway {

    private final ChatClient chatClient;
    private final AiPricing pricing;
    private final AiInvocationRecorder recorder;
    private final MeterRegistry meterRegistry;
    private final String defaultModel;

    public AiGateway(ChatClient chatClient, AiPricing pricing, AiInvocationRecorder recorder,
                     MeterRegistry meterRegistry, String defaultModel) {
        this.chatClient = chatClient;
        this.pricing = pricing;
        this.recorder = recorder != null ? recorder : AiInvocationRecorder.NONE;
        this.meterRegistry = meterRegistry;
        this.defaultModel = defaultModel;
    }

    public <T> AiResult<T> call(AiCall call, Class<T> type) {
        String promptVersion = call.prompt().label();
        String system = call.prompt().renderSystem(call.variables());
        String user = call.prompt().renderUser(call.variables());
        long start = System.nanoTime();
        try {
            ResponseEntity<ChatResponse, T> response = chatClient.prompt()
                    .templateRenderer(new NoOpTemplateRenderer())
                    .system(system)
                    .user(user)
                    .advisors(AdvisorParams.ENABLE_NATIVE_STRUCTURED_OUTPUT)
                    .call()
                    .responseEntity(type);
            long latencyMs = elapsedMs(start);
            T value = response.entity();
            if (value == null) {
                throw new IllegalStateException("The model returned no structured " + type.getSimpleName());
            }
            AiUsage usage = usage(response.response(), promptVersion, latencyMs);
            recorder.record(new AiInvocationRecorder.Invocation(call.task(), promptVersion, usage.model(),
                    call.documentId(), call.communicationId(), true, usage, null, call.correlationId()));
            count(call.task(), usage, "success");
            log.info("AI {} done: model={}, prompt={}, tokens={}/{}, {} ms", call.task(), usage.model(), promptVersion,
                    usage.tokensIn(), usage.tokensOut(), latencyMs);
            return new AiResult<>(value, usage);
        } catch (RuntimeException e) {
            long latencyMs = elapsedMs(start);
            AiUsage usage = new AiUsage(defaultModel, promptVersion, 0, 0, latencyMs, null);
            recorder.record(new AiInvocationRecorder.Invocation(call.task(), promptVersion, defaultModel,
                    call.documentId(), call.communicationId(), false, usage,
                    e.getClass().getSimpleName() + ": " + e.getMessage(), call.correlationId()));
            count(call.task(), usage, "failure");
            throw e;
        }
    }

    private AiUsage usage(ChatResponse response, String promptVersion, long latencyMs) {
        ChatResponseMetadata metadata = response != null ? response.getMetadata() : null;
        String model = metadata != null && metadata.getModel() != null && !metadata.getModel().isBlank()
                ? metadata.getModel() : defaultModel;
        Usage usage = metadata != null ? metadata.getUsage() : null;
        int in = usage != null && usage.getPromptTokens() != null ? usage.getPromptTokens() : 0;
        int out = usage != null && usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0;
        BigDecimal cost = pricing.cost(model, in, out);
        return new AiUsage(model, promptVersion, in, out, latencyMs, cost);
    }

    private void count(AiTask task, AiUsage usage, String outcome) {
        if (meterRegistry == null) {
            return;
        }
        String model = usage.model() != null ? usage.model() : "unknown";
        String taskTag = task.name().toLowerCase();
        meterRegistry.counter("docpilot.ai.calls", "task", taskTag, "model", model, "outcome", outcome).increment();
        if (usage.tokensIn() > 0 || usage.tokensOut() > 0) {
            meterRegistry.counter("docpilot.ai.tokens", "task", taskTag, "model", model, "direction", "input")
                    .increment(usage.tokensIn());
            meterRegistry.counter("docpilot.ai.tokens", "task", taskTag, "model", model, "direction", "output")
                    .increment(usage.tokensOut());
        }
        if (usage.costUsd() != null) {
            Counter.builder("docpilot.ai.cost").baseUnit("usd").description("Model cost from docpilot.ai.pricing")
                    .tags("task", taskTag, "model", model).register(meterRegistry)
                    .increment(usage.costUsd().doubleValue());
        }
    }

    private static long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }
}
