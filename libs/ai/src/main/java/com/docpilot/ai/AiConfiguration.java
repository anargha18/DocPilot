package com.docpilot.ai;

import com.docpilot.ai.analysis.DocumentAnalyzer;
import com.docpilot.ai.generation.CommunicationWriter;
import com.docpilot.ai.generation.GroundingRetriever;
import com.docpilot.ai.mock.MockChatModel;
import com.docpilot.ai.mock.MockEmbeddingModel;
import com.docpilot.ai.prompt.PromptCatalog;
import com.docpilot.ai.text.TokenCounter;
import io.micrometer.context.ContextExecutorService;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** AI wiring (ADR-0011): models (OpenAI or the offline mock), prompt catalog, gateway, analyzer, writer. */
@Slf4j
@Configuration
@EnableConfigurationProperties(AiProperties.class)
public class AiConfiguration {

    @Bean
    @Primary
    @ConditionalOnProperty(name = "docpilot.ai.mock", havingValue = "true", matchIfMissing = true)
    public ChatModel chatModel() {
        return new MockChatModel();
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "docpilot.ai.mock", havingValue = "true", matchIfMissing = true)
    public EmbeddingModel embeddingModel() {
        return new MockEmbeddingModel();
    }

    @Bean
    @ConditionalOnMissingBean(ChatClient.class)
    public ChatClient chatClient(ChatClient.Builder chatClientBuilder) {
        return chatClientBuilder.build();
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "simple")
    public VectorStore simpleVectorStore(EmbeddingModel embeddingModel) {
        return SimpleVectorStore.builder(embeddingModel).build();
    }

    @Bean
    public PromptCatalog promptCatalog(AiProperties properties) {
        return new PromptCatalog(properties);
    }

    @Bean
    public TokenCounter tokenCounter() {
        return new TokenCounter();
    }

    @Bean
    public AiGateway aiGateway(ChatClient chatClient, ChatModel chatModel, AiProperties properties,
                               ObjectProvider<AiInvocationRecorder> recorder, ObjectProvider<MeterRegistry> meterRegistry) {
        String defaultModel = defaultModel(chatModel);
        log.info("AI gateway: model={}, mock={}, prompts={}", defaultModel, properties.isMock(), properties.getPrompts());
        return new AiGateway(chatClient, new AiPricing(properties.getPricing()),
                recorder.getIfAvailable(() -> AiInvocationRecorder.NONE), meterRegistry.getIfAvailable(), defaultModel);
    }

    /** Section calls of the map step; virtual threads that carry the trace context (spans stay connected). */
    @Bean(destroyMethod = "shutdown")
    public ExecutorService aiMapExecutor() {
        return ContextExecutorService.wrap(Executors.newVirtualThreadPerTaskExecutor(),
                () -> ContextSnapshotFactory.builder().build().captureAll());
    }

    @Bean
    public DocumentAnalyzer documentAnalyzer(AiGateway gateway, PromptCatalog prompts, TokenCounter tokenCounter,
                                             AiProperties properties,
                                             @Qualifier("aiMapExecutor") ExecutorService aiMapExecutor) {
        return new DocumentAnalyzer(gateway, prompts, tokenCounter, properties.getAnalysis(), aiMapExecutor);
    }

    @Bean
    public CommunicationWriter communicationWriter(AiGateway gateway, PromptCatalog prompts) {
        return new CommunicationWriter(gateway, prompts);
    }

    @Bean
    public GroundingRetriever groundingRetriever(DocumentEmbeddingService embeddings, TokenCounter tokenCounter,
                                                 AiProperties properties) {
        return new GroundingRetriever(embeddings, tokenCounter, properties.getGeneration());
    }

    private static String defaultModel(ChatModel chatModel) {
        try {
            ChatOptions options = chatModel.getOptions();
            return options != null ? options.getModel() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
