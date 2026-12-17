package vip.mate.llm.chatmodel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import vip.mate.llm.model.ModelConfigEntity;
import vip.mate.llm.model.ModelProviderEntity;
import vip.mate.llm.oauth.OpenAIOAuthService;
import vip.mate.llm.service.ModelConfigService;
import vip.mate.llm.service.ModelDiscoveryService;
import vip.mate.llm.service.ModelProviderService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class OpenAiCompatibleGatewayRoutingTest {
    @ParameterizedTest
    @CsvSource({"/llm/apis/ais-v2/,false,/llm/apis/ais-v2/chat/completions",
            "/api/v3,false,/api/v3/chat/completions", "/v1/,false,/v1/chat/completions",
            "/proxy,false,/proxy/v1/chat/completions",
            "/llm/apis/ais-v2/,true,/llm/apis/ais-v2/custom/chat"})
    void actualChatAndProbeSendTheSameCorrectUrl(String suffix, boolean explicit, String expected) throws Exception {
        var paths = new CopyOnWriteArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().getPath());
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"id\":\"fixture\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"fixture\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"OK\"},\"finish_reason\":\"stop\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        try {
            var provider = new ModelProviderEntity();
            provider.setProviderId("fixture"); provider.setChatModel("OpenAIChatModel");
            provider.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + suffix);
            provider.setApiKey("fixture");
            var providers = mock(ModelProviderService.class);
            when(providers.getProviderConfig("fixture")).thenReturn(provider);
            when(providers.isProviderConfigured("fixture")).thenReturn(true);
            when(providers.hasUsableApiKey("fixture")).thenReturn(true);
            when(providers.readProviderGenerateKwargs(provider)).thenReturn(explicit ? Map.of("completionsPath", "custom/chat") : Map.of());
            var beans = new StaticListableBeanFactory();
            var builder = new OpenAiCompatibleChatModelBuilder(providers, new ObjectMapper(),
                    beans.getBeanProvider(RestClient.Builder.class), beans.getBeanProvider(WebClient.Builder.class),
                    beans.getBeanProvider(ObservationRegistry.class));
            var model = new ModelConfigEntity(); model.setModelName("fixture");
            assertThat(builder.build(model, provider, RetryTemplate.builder().maxAttempts(1).build()).call("ping")).isEqualTo("OK");
            var discovery = new ModelDiscoveryService(providers, mock(ModelConfigService.class), new ObjectMapper(), mock(OpenAIOAuthService.class));
            assertThat(discovery.testModel("fixture", "fixture").isSuccess()).isTrue();
            assertThat(paths).containsExactly(expected, expected);
        } finally { server.stop(0); }
    }
}
