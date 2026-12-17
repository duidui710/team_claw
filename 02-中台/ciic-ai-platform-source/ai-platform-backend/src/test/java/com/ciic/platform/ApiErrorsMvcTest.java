package com.ciic.platform;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.http.HttpMethod;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class ApiErrorsMvcTest {
 @RestController static class Sample {
  @GetMapping("/missing") String missing() throws NoResourceFoundException {throw new NoResourceFoundException(HttpMethod.GET,"private-path-value","/missing");}
  @GetMapping("/number") String number(@RequestParam("count") int count){return "ok";}
  @PostMapping(value="/json",consumes="application/json") String json(){return "ok";}
  @GetMapping("/failure") String failure(){throw new IllegalStateException("private-server-value");}
  @GetMapping("/business") String business(){throw new ApiException(409,"CUSTOM_CONFLICT","业务冲突");}
 }
 MockMvc mvc=MockMvcBuilders.standaloneSetup(new Sample()).setControllerAdvice(new ApiErrors()).build();
 @Test void missingResourceIs404WithoutPrivatePath() throws Exception {mvc.perform(get("/missing")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND")).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private-path-value"))));}
 @Test void wrongMethodPreservesAllow() throws Exception {mvc.perform(post("/number")).andExpect(status().isMethodNotAllowed()).andExpect(header().string("Allow",org.hamcrest.Matchers.containsString("GET"))).andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));}
 @Test void malformedOrMissingParametersAre400() throws Exception {mvc.perform(get("/number")).andExpect(status().isBadRequest());mvc.perform(get("/number").param("count","private-invalid-number")).andExpect(status().isBadRequest()).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private-invalid-number"))));}
 @Test void unsupportedMediaIs415() throws Exception {mvc.perform(post("/json").contentType("text/plain").content("private-body")).andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));}
 @Test void realInternalFailureKeepsOpaqueReference() throws Exception {mvc.perform(get("/failure")).andExpect(status().isInternalServerError()).andExpect(jsonPath("$.reference").isNotEmpty()).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private-server-value"))));}
 @Test void knownBusinessErrorIsUnchanged() throws Exception {mvc.perform(get("/business")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CUSTOM_CONFLICT")).andExpect(jsonPath("$.message").value("业务冲突"));}
}
