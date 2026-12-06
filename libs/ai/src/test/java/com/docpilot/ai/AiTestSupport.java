package com.docpilot.ai;

import com.docpilot.ai.mock.MockChatModel;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** A gateway over a real {@link ChatClient} and the given model, with a recorder that keeps the invocations. */
public final class AiTestSupport {

    public static final class RecordingRecorder implements AiInvocationRecorder {
        public final List<Invocation> invocations = new CopyOnWriteArrayList<>();

        @Override
        public void record(Invocation invocation) {
            invocations.add(invocation);
        }
    }

    private AiTestSupport() {
    }

    public static AiGateway gateway(ChatModel model, AiInvocationRecorder recorder) {
        AiPricing pricing = new AiPricing(Map.of(MockChatModel.MODEL,
                new AiProperties.Price(new BigDecimal("1.00"), new BigDecimal("2.00"))));
        return new AiGateway(ChatClient.create(model), pricing, recorder, null, MockChatModel.MODEL);
    }

    public static AiGateway mockGateway(AiInvocationRecorder recorder) {
        return gateway(new MockChatModel(), recorder);
    }
}
