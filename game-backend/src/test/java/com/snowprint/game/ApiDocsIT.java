package com.snowprint.game;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.yaml.snakeyaml.Yaml;

/**
 * The hand-written API description (static/openapi.yaml) is served without a token, Swagger UI
 * shows it, and it lists exactly the endpoints the application exposes, so it can't silently
 * drift from the code.
 */
class ApiDocsIT extends IntegrationTest {

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Test
    void theApiDescriptionListsExactlyTheApplicationsEndpoints() {
        ResponseEntity<String> response = http.getForEntity("/openapi.yaml", String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);

        Map<String, Map<String, Object>> paths = new Yaml().<Map<String, Map<String, Map<String, Object>>>>load(
                response.getBody()).get("paths");
        Set<String> documented = new TreeSet<>();
        paths.forEach((path, operations) ->
                operations.keySet().forEach(method -> documented.add(method.toUpperCase() + " " + path)));

        Set<String> exposed = new TreeSet<>();
        mappings.getHandlerMethods().forEach((info, handler) -> {
            if (handler.getBeanType().getPackageName().startsWith("com.snowprint.game")) {
                info.getMethodsCondition().getMethods().forEach(method ->
                        info.getPatternValues().forEach(path -> exposed.add(method.name() + " " + path)));
            }
        });

        assertThat(documented).isEqualTo(exposed);
    }

    @Test
    void swaggerUiShowsTheFile() {
        ResponseEntity<String> page = http.getForEntity("/swagger-ui.html", String.class);
        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getBody()).contains("url: \"/openapi.yaml\"");
        assertThat(http.getForEntity("/webjars/swagger-ui/swagger-ui-bundle.js", String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }
}
