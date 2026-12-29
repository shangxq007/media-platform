package com.example.platform.preview;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test","preview"})
@TestPropertySource(properties={"app.security.enabled=true","app.security.oauth2.enabled=false",
        "app.identity.api-key-auth-enabled=false","app.outbox.dispatcher-enabled=false","storage.s3.enabled=false",
        "app.security.jwt.secret-key=ep16-isolated-preview-upload-key-at-least-256-bits"})
class PreviewUploadHttpTest extends PostgresTestContainerSupport {
    static final String SECRET="ep16-isolated-preview-upload-key-at-least-256-bits";
    static final Path ROOT=createRoot();
    static Path createRoot(){try{return Files.createTempDirectory("ep16-preview-http-");}catch(Exception e){throw new IllegalStateException(e);}}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){registry.add("app.storage.local-root",ROOT::toString);}
    @AfterAll static void cleanup() throws Exception {try(var files=Files.walk(ROOT)){for(Path p:files.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}}
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    final HttpClient http=HttpClient.newHttpClient();
    String tenant;
    @BeforeEach void scope(){
        tenant="prev-"+UUID.randomUUID();
        jdbc.update("insert into identity.tenant(id,name,status,created_at) values (?,?,'ACTIVE',now())",tenant,"Preview fixture");
        String role="prev-"+UUID.randomUUID(),permission="prev-"+UUID.randomUUID();
        jdbc.update("insert into identity.role(id,role_key,name,scope,created_at) values (?,?,?,'TENANT',now())",role,role,"Preview upload");
        jdbc.update("insert into identity.permission(id,permission_key,name,created_at) values (?,'WRITE','Write',now()) on conflict(permission_key) do nothing",permission);
        permission=jdbc.queryForObject("select id from identity.permission where permission_key='WRITE'",String.class);
        jdbc.update("insert into identity.role_permission(id,role_id,permission_id,created_at) values (?,?,?,now())","rp-"+UUID.randomUUID(),role,permission);
        jdbc.update("insert into identity.user_role_assignment(id,tenant_id,workspace_id,user_id,role_id,created_at) values (?,?,?,'preview-user',?,now())","ra-"+UUID.randomUUID(),tenant,tenant,role);
    }
    String token(String user){return io.jsonwebtoken.Jwts.builder().subject(user).claim("tenantId",tenant).claim("roles",List.of("USER"))
            .expiration(new Date(System.currentTimeMillis()+600000)).signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).compact();}
    byte[] media() throws Exception {try(var input=getClass().getResourceAsStream("/render-output-fixture.mp4")){return Objects.requireNonNull(input).readAllBytes();}}
    HttpResponse<String> upload(String key,String bearer,byte[] bytes,String tenantHeader) throws Exception {
        return uploadAt("/api/preview/media",key,bearer,bytes,tenantHeader);
    }
    HttpResponse<String> uploadAt(String path,String key,String bearer,byte[] bytes,String tenantHeader) throws Exception {
        String boundary="ep16-boundary";
        var body=new java.io.ByteArrayOutputStream();
        body.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"input.mp4\"\r\nContent-Type: video/mp4\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(bytes);body.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                .header("Content-Type","multipart/form-data; boundary="+boundary);
        if(key!=null)request.header("Idempotency-Key",key);
        if(bearer!=null)request.header("Authorization","Bearer "+bearer);
        if(tenantHeader!=null)request.header("X-Tenant-Id",tenantHeader);
        return http.send(request.POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(),HttpResponse.BodyHandlers.ofString());
    }
    @Autowired List<org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping> mappings;

    private void assertRetired(String key, String bearer, byte[] content, String hint) throws Exception {
        var response=upload(key,bearer,content,hint);
        assertTrue(Set.of(401,403,404,405).contains(response.statusCode()),"unexpected retired route status " + response.statusCode());
        assertTrue(response.headers().firstValue("Idempotency-Key").isEmpty());
        assertFalse(response.body().contains("mediaId"));
        assertEquals(0L,jdbc.queryForObject("select count(*) from storage.storage_write_intent where tenant_id=?",Long.class,tenant));
        assertEquals(0L,jdbc.queryForObject("select count(*) from render.product where tenant_id=?",Long.class,tenant));
    }

    @Test void runtimeContractKeepsScopedAccessAndOmitsRetiredMediaRoutes() throws Exception {
        OutboxOpenApiTest.assertContract(port, false);
    }

    @Test void retiredRenderProbesCannotCreateJobsOrReserveSubmissionKeys() throws Exception {
        assertFalse(mappings.stream().flatMap(mapping -> mapping.getHandlerMethods().keySet().stream())
                .flatMap(route -> route.getPatternValues().stream())
                .anyMatch(route -> route.equals("/api/first-render") || route.startsWith("/api/first-render/")));
        for (String suffix : List.of("", "/plans", "/jobs")) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/first-render" + suffix))
                    .header("Authorization", "Bearer " + token("preview-user"))
                    .header("Content-Type", "application/json")
                    .header("Idempotency-Key", "retired-render")
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            assertTrue(Set.of(403, 404, 405).contains(response.statusCode()), "status " + response.statusCode());
            assertFalse(response.body().contains("renderJobId"));
        }
        for (String table : List.of("render.render_job", "render.render_submission_idempotency",
                                     "storage.storage_write_intent", "render.product")) {
            assertEquals(0L, jdbc.queryForObject("select count(*) from " + table + " where tenant_id=?", Long.class, tenant));
        }
    }

    @Test void rawUploadCannotIssueProductsOrWriteStorage() throws Exception {
        String path="/api/tenants/"+tenant+"/projects/preview-project/upload/raw-media";
        assertFalse(mappings.stream().flatMap(mapping -> mapping.getHandlerMethods().keySet().stream())
                .flatMap(route -> route.getPatternValues().stream()).anyMatch(route -> route.endsWith("/upload/raw-media")));
        List<Path> before;
        try (var files=Files.walk(ROOT)) { before=files.sorted().toList(); }
        for (String user : List.of("preview-user","denied-user","anonymous")) {
            var response=uploadAt(path,"retired","anonymous".equals(user)?null:token(user),media(),tenant);
            assertTrue(Set.of(401,403,404,405).contains(response.statusCode()));
            assertFalse(response.body().contains("productId"));
        }
        try (var files=Files.walk(ROOT)) { assertEquals(before,files.sorted().toList()); }
        assertEquals(0L,jdbc.queryForObject("select count(*) from storage.storage_write_intent where tenant_id=?",Long.class,tenant));
        assertEquals(0L,jdbc.queryForObject("select count(*) from render.product where tenant_id=?",Long.class,tenant));
    }

    @Test void noRegisteredUploadHandlerOrEvenAuthorizedWrite() throws Exception {
        var routes = mappings.stream().flatMap(mapping -> mapping.getHandlerMethods().entrySet().stream()).toList();
        assertTrue(routes.stream().anyMatch(route ->
                route.getValue().getBeanType().equals(com.example.platform.artifact.api.SourceArtifactContentController.class)
                && route.getKey().getMethodsCondition().getMethods().contains(org.springframework.web.bind.annotation.RequestMethod.GET)
                && route.getKey().getPatternValues().contains("/api/tenants/{tenantId}/projects/{projectId}/source-artifacts/{artifactId}/content")));
        assertFalse(routes.stream().flatMap(route -> route.getKey().getPatternValues().stream())
                .anyMatch(path -> path.matches("/api/preview/media/?")
                        || path.matches("/api/(?:projects/[^/]+/|assets/[^/]+/)?products(?:/.*)?")));
        for(int i=0;i<2;i++) assertRetired("retry",token("preview-user"),media(),null);
    }

    @Test void missingOrDeniedAuthenticationAndWrongTenantCannotWrite() throws Exception {
        assertRetired("missing",null,media(),null);
        assertRetired("denied",token("denied"),media(),null);
        assertRetired("foreign",token("preview-user"),media(),"another-tenant");
    }

    @Test void missingKeyAndEmptyContentCannotRestoreTheRoute() throws Exception {
        assertRetired(null,token("preview-user"),media(),null);
        assertRetired("empty",token("preview-user"),new byte[0],null);
    }
}
