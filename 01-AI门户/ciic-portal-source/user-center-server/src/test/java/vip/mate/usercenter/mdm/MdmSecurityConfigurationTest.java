package vip.mate.usercenter.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.FilterChain;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

class MdmSecurityConfigurationTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef0123456789";
    private static final String ENVELOPE = "{\"batchId\":\"b1\",\"items\":[]}";
    private static final String PERSONS_PATH = "/api/v1/integrations/mdm/persons";

    private static FilterChain recordingChain(AtomicBoolean called) {
        return (request, response) -> called.set(true);
    }

    @Test
    void filterRejectsMissingKey() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean(false);
        new MdmSecurityConfiguration.ApiKeyFilter(KEY)
                .doFilter(new MockHttpServletRequest(), response, recordingChain(chainCalled));
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("Invalid MDM API key");
        assertThat(chainCalled).isFalse();
    }

    @Test
    void filterRejectsWrongKey() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-MDM-API-Key", "not-the-configured-key");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean(false);
        new MdmSecurityConfiguration.ApiKeyFilter(KEY)
                .doFilter(request, response, recordingChain(chainCalled));
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(chainCalled).isFalse();
    }

    @Test
    void filterPassesCorrectKey() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-MDM-API-Key", KEY);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean(false);
        new MdmSecurityConfiguration.ApiKeyFilter(KEY)
                .doFilter(request, response, recordingChain(chainCalled));
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(chainCalled).isTrue();
    }

    @Nested
    @WebMvcTest(MdmController.class)
    @Import(MdmSecurityConfiguration.class)
    @TestPropertySource(properties = {
            "user-center.mdm.enabled=true",
            "user-center.mdm.require-api-key=true",
            "user-center.mdm.api-key=" + KEY
    })
    class ApiKeyEnforcedMode {

        @MockitoBean
        private MdmDirectoryIngestionService service;

        @MockitoBean
        private MdmReceiptLog receipts;

        @Autowired
        private MockMvc mvc;

        @Test
        void missingHeaderIsRejected() throws Exception {
            mvc.perform(post(PERSONS_PATH).contentType(MediaType.APPLICATION_JSON).content(ENVELOPE))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().string(containsString("Invalid MDM API key")));
        }

        @Test
        void validHeaderReachesController() throws Exception {
            when(service.receive(eq(MdmDirectoryIngestionService.Kind.PERSON), any(JsonNode.class)))
                    .thenReturn(new MdmDirectoryIngestionService.BatchResult("b1", "1", List.of()));
            mvc.perform(post(PERSONS_PATH)
                            .header("X-MDM-API-Key", KEY)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(ENVELOPE))
                    .andExpect(status().isOk());
        }
    }

    @Nested
    @WebMvcTest(MdmController.class)
    @Import(MdmSecurityConfiguration.class)
    @TestPropertySource(properties = {
            "user-center.mdm.enabled=true",
            "user-center.mdm.require-api-key=false"
    })
    class ApiKeyDisabledMode {

        @MockitoBean
        private MdmDirectoryIngestionService service;

        @MockitoBean
        private MdmReceiptLog receipts;

        @Autowired
        private MockMvc mvc;

        @Test
        void missingHeaderReachesController() throws Exception {
            when(service.receive(eq(MdmDirectoryIngestionService.Kind.PERSON), any(JsonNode.class)))
                    .thenReturn(new MdmDirectoryIngestionService.BatchResult("b1", "1", List.of()));
            mvc.perform(post(PERSONS_PATH).contentType(MediaType.APPLICATION_JSON).content(ENVELOPE))
                    .andExpect(status().isOk());
        }
    }
}
