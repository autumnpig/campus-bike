package cn.campusbike.health;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class HealthEndpointIT {
  private static final String HEALTH_PATH = "/api/v1/health";
  private static final String REQUEST_ID = "X-Request-Id";

  @Autowired private HikariDataSource dataSource;
  @Autowired private TestRestTemplate http;
  @Autowired private ObjectMapper json;

  @Test
  void reportsReadyAndThenUnavailableWhenTheConnectionPoolCloses() throws Exception {
    OpenApiInteractionValidator validator =
        OpenApiInteractionValidator.createForSpecificationUrl(
                Path.of("../../docs/openapi.yaml").toUri().toString())
            .build();

    String readyRequestId = assertHealthResponse(validator, 200, 0, true);
    dataSource.close();
    String unavailableRequestId = assertHealthResponse(validator, 503, 5001, false);
    assertThat(unavailableRequestId).isNotEqualTo(readyRequestId);
  }

  private String assertHealthResponse(
      OpenApiInteractionValidator validator, int status, int code, boolean ready) throws Exception {
    ResponseEntity<String> response = http.getForEntity(HEALTH_PATH, String.class);
    assertThat(response.getStatusCode().value()).isEqualTo(status);
    String requestId = response.getHeaders().getFirst(REQUEST_ID);
    assertThat(requestId).isNotBlank();

    JsonNode body = json.readTree(response.getBody());
    assertThat(body.path("requestId").asText()).isEqualTo(requestId);
    assertThat(body.path("code").intValue()).isEqualTo(code);
    assertThat(body.path("data").path("ready").booleanValue()).isEqualTo(ready);

    var report =
        validator.validateResponse(
            HEALTH_PATH,
            Request.Method.GET,
            SimpleResponse.Builder.status(status)
                .withContentType(response.getHeaders().getContentType().toString())
                .withHeader(REQUEST_ID, requestId)
                .withBody(response.getBody())
                .build());
    assertThat(report.hasErrors()).withFailMessage(report.toString()).isFalse();
    return requestId;
  }
}
