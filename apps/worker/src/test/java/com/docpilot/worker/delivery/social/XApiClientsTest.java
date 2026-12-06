package com.docpilot.worker.delivery.social;

import com.docpilot.observability.PipelineObservations;
import com.docpilot.worker.delivery.DeliveryReceipt;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class XApiClientsTest {

    private final PipelineObservations observations = new PipelineObservations(ObservationRegistry.NOOP);

    private static XDeliveryProperties apiProperties() {
        XDeliveryProperties properties = new XDeliveryProperties();
        properties.setMode(XDeliveryProperties.Mode.API);
        properties.setBaseUrl("https://api.x.test/");
        properties.setApiKey("key");
        properties.setApiSecret("secret");
        properties.setAccessToken("token");
        properties.setAccessTokenSecret("token-secret");
        return properties;
    }

    @Test
    void simulatorPublishesNothingAndSaysSo() {
        DeliveryReceipt receipt = new SimulatedXApiClient(observations).postTweet("Hello #DocPilot");
        assertThat(receipt.simulated()).isTrue();
        assertThat(receipt.externalId()).startsWith(SimulatedXApiClient.ID_PREFIX);
    }

    @Test
    void realClientPostsSignedJsonAndReturnsThePostId() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.x.test/2/tweets"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", startsWith("OAuth oauth_consumer_key=\"key\"")))
                .andExpect(content().json("{\"text\":\"Revenue up 18% #DocPilot\"}"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"data\":{\"id\":\"1867000000000000001\",\"text\":\"Revenue up 18% #DocPilot\"}}"));

        DeliveryReceipt receipt = new XApiV2Client(apiProperties(), observations, builder,
                Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZoneOffset.UTC)).postTweet("Revenue up 18% #DocPilot");

        assertThat(receipt).isEqualTo(DeliveryReceipt.real("1867000000000000001"));
        server.verify();
    }

    @Test
    void providerErrorsFailTheCallWithStatusAndBody() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.x.test/2/tweets"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"title\":\"Too Many Requests\"}"));

        XApiV2Client client = new XApiV2Client(apiProperties(), observations, builder, Clock.systemUTC());

        assertThatThrownBy(() -> client.postTweet("x")).hasMessageContaining("X API returned 429")
                .hasMessageContaining("Too Many Requests");
        server.verify();
    }

    @Test
    void apiModeWithoutCredentialsFailsAtStartup() {
        XDeliveryProperties properties = apiProperties();
        properties.setAccessTokenSecret(" ");
        assertThatThrownBy(() -> new XApiV2Client(properties, observations))
                .hasMessageContaining("X_ACCESS_TOKEN_SECRET");
    }

    @Test
    void successWithoutAnIdIsAFailure() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.x.test/2/tweets"))
                .andRespond(withSuccess("{\"errors\":[{\"detail\":\"duplicate\"}]}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> new XApiV2Client(apiProperties(), observations, builder, Clock.systemUTC())
                .postTweet("x")).hasMessageContaining("no post id");
    }
}
