package com.adhar.kit.commons.web;

import com.adhar.kit.commons.config.AdharCommonsAutoConfiguration;
import com.adhar.kit.commons.model.ErrorResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every RFC 9457 problem that leaves a service through Spring MVC carries {@code instance}, the
 * path of the request it answers - whoever wrote the problem. Spring Framework 7.1 stopped filling
 * in a missing {@code instance} itself, so a service on Spring Boot 4.2 answered an unknown path
 * with {@code {"detail":"No static resource no-such-endpoint.","status":404,"title":"Not Found"}}
 * and the scaffolded API test asserting {@code instance: '/no-such-endpoint'} failed.
 */
class ProblemInstanceMvcTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    JacksonAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    AdharCommonsAutoConfiguration.class))
            .withUserConfiguration(ProblemsController.class);

    /** The scaffolded service: Spring Boot's own problem handler answers Spring MVC's exceptions. */
    @Test
    void springBootsProblemHandlerAnswersWithTheRequestPathAsInstance() {
        runner.withPropertyValues("spring.mvc.problemdetails.enabled=true").run(context -> {
            MockMvc mvc = mvc(context);
            mvc.perform(get("/no-such-endpoint"))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.status").value(404))
                    .andExpect(jsonPath("$.title").value("Not Found"))
                    .andExpect(jsonPath("$.instance").value("/no-such-endpoint"))
                    // Spring Boot's handler wrote it, not the kit's: no kit error code.
                    .andExpect(jsonPath("$.code").doesNotExist());
            mvc.perform(post("/problems/unset"))
                    .andExpect(status().isMethodNotAllowed())
                    .andExpect(jsonPath("$.title").value("Method Not Allowed"))
                    .andExpect(jsonPath("$.instance").value("/problems/unset"));
        });
    }

    @Test
    void aProblemAControllerWritesIsGivenTheRequestPath() {
        runner.run(context -> {
            MockMvc mvc = mvc(context);
            mvc.perform(get("/problems/unset"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.detail").value("taken"))
                    .andExpect(jsonPath("$.instance").value("/problems/unset"));
            mvc.perform(get("/problems/entity"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.instance").value("/problems/entity"));
        });
    }

    @Test
    void anInstanceAlreadySetIsKept() {
        runner.run(context -> mvc(context).perform(get("/problems/named"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.instance").value("/orders/7/shipment")));
    }

    @Test
    void theScopeNeverStillNamesTheInstanceOfAProblem() {
        runner.withPropertyValues("adhar.commons.exception-handler.problem-details=never",
                        "spring.mvc.problemdetails.enabled=true")
                .run(context -> {
                    MockMvc mvc = mvc(context);
                    mvc.perform(get("/problems/unset"))
                            .andExpect(jsonPath("$.instance").value("/problems/unset"));
                    mvc.perform(get("/no-such-endpoint"))
                            .andExpect(status().isNotFound())
                            .andExpect(jsonPath("$.instance").value("/no-such-endpoint"));
                    // An ErrorResponse is still not converted under `never`.
                    mvc.perform(get("/problems/handmade"))
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.code").value("HANDMADE"))
                            .andExpect(jsonPath("$.status").doesNotExist())
                            .andExpect(jsonPath("$.instance").doesNotExist());
                });
    }

    @Test
    void theKitsOwnProblemsCarryTheRequestPath() {
        runner.withPropertyValues("adhar.commons.exception-handler.problem-details=always").run(context -> {
            MockMvc mvc = mvc(context);
            // Answered by the kit's handler (no spring.mvc.problemdetails): its error code, as a problem.
            mvc.perform(get("/no-such-endpoint"))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                    .andExpect(jsonPath("$.instance").value("/no-such-endpoint"));
            mvc.perform(get("/problems/thrown"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.instance").value("/problems/thrown"));
            // An ErrorResponse a controller built without a path.
            mvc.perform(get("/problems/handmade"))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("HANDMADE"))
                    .andExpect(jsonPath("$.instance").value("/problems/handmade"));
        });
    }

    private static MockMvc mvc(AssertableWebApplicationContext context) {
        return MockMvcBuilders.webAppContextSetup(context).build();
    }

    @RestController
    static class ProblemsController {

        @GetMapping("/problems/unset")
        public ProblemDetail unset() {
            return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "taken");
        }

        @GetMapping("/problems/entity")
        public ResponseEntity<ProblemDetail> entity() {
            return ResponseEntity.of(ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "taken")).build();
        }

        @GetMapping("/problems/named")
        public ProblemDetail named() {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "already shipped");
            problem.setInstance(URI.create("/orders/7/shipment"));
            return problem;
        }

        @GetMapping("/problems/thrown")
        public String thrown() {
            throw new ErrorResponseException(HttpStatus.CONFLICT);
        }

        @GetMapping("/problems/handmade")
        public ResponseEntity<ErrorResponse> handmade() {
            return ResponseEntity.badRequest().body(ErrorResponse.of("HANDMADE", "made by hand"));
        }
    }
}
