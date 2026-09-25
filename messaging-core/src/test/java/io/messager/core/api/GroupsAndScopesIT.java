package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.messager.core.application.*;
import io.messager.core.domain.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("mock-whatsapp")
@Testcontainers
@TestPropertySource(properties={"messaging.jwt.secret=test-secret-at-least-32-bytes-long-000000",
    "messaging.jwt.issuer=test-issuer","messaging.jwt.audience=test-audience",
    "messaging.admin.token=test-admin-token","spring.jpa.properties.hibernate.default_schema=messaging_core"})
class GroupsAndScopesIT {
    @TestConfiguration static class Database {
        @Bean @ServiceConnection PostgreSQLContainer<?> postgresContainer() { return new PostgreSQLContainer<>("postgres:17-alpine"); }
    }
    @Autowired TestRestTemplate http;
    @Autowired TenantRepository tenants;
    @Autowired ContactRepository contacts;
    @Autowired AccessTokenIssuer tokens;

    @Test void groupMembershipAndScopesAreTenantScopedAndDocumented() {
        TenantId tenantA=newTenant(); TenantId tenantB=newTenant();
        Contact contact=contacts.findOrCreate(tenantA,ChannelType.WHATSAPP,"+5511999999999");
        HttpHeaders authA=auth(tenantA); HttpHeaders authB=auth(tenantB);
        var created=http.exchange("/api/v1/groups",HttpMethod.POST,new HttpEntity<>("{\"name\":\"Equipe\"}",authA),JsonNode.class);
        assertEquals(HttpStatus.CREATED,created.getStatusCode());
        String groupId=created.getBody().path("id").asText();
        assertEquals(HttpStatus.CONFLICT,http.exchange("/api/v1/groups",HttpMethod.POST,
            new HttpEntity<>("{\"name\":\"Equipe\"}",authA),String.class).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND,http.exchange("/api/v1/groups/"+groupId+"/members",HttpMethod.GET,new HttpEntity<>(authB),String.class).getStatusCode());
        var add=http.exchange("/api/v1/groups/"+groupId+"/members",HttpMethod.POST,
            new HttpEntity<>("{\"contactId\":\""+contact.id().value()+"\"}",authA),String.class);
        assertEquals(HttpStatus.CREATED,add.getStatusCode());
        var members=http.exchange("/api/v1/groups/"+groupId+"/members",HttpMethod.GET,new HttpEntity<>(authA),JsonNode.class);
        assertEquals(contact.id().value().toString(),members.getBody().get(0).asText());
        String scopePath="/api/v1/contacts/"+contact.id().value()+"/scopes";
        assertEquals(HttpStatus.NOT_FOUND,http.exchange(scopePath,HttpMethod.GET,new HttpEntity<>(authB),String.class).getStatusCode());
        var replaced=http.exchange(scopePath,HttpMethod.PUT,new HttpEntity<>("{\"scopes\":[\"AUTOMATION_INBOUND\"]}",authA),JsonNode.class);
        assertEquals(HttpStatus.OK,replaced.getStatusCode());
        assertEquals("AUTOMATION_INBOUND",replaced.getBody().get(0).asText());
        var docs=http.getForObject("/v3/api-docs",JsonNode.class).path("paths");
        assertTrue(docs.has("/api/v1/groups"));
        assertTrue(docs.has("/api/v1/groups/{id}/members"));
        assertTrue(docs.has("/api/v1/contacts/{contactId}/scopes"));
        assertTrue(docs.path("/api/v1/contacts/{contactId}/scopes").has("put"));
        assertTrue(docs.path("/api/v1/groups").path("post").path("description").asText().contains("Example request"));
        assertTrue(docs.path("/api/v1/groups").path("post").path("responses").has("409"));
        assertTrue(docs.path("/api/v1/groups/{id}/members").has("post"));
        assertTrue(docs.path("/api/v1/groups/{id}/members/{contactId}").has("delete"));
        assertTrue(docs.path("/api/v1/contacts/{contactId}/scopes").path("put").path("responses").has("400"));
        assertTrue(docs.path("/api/v1/channels").path("post").path("responses").has("502"));
    }

    private TenantId newTenant() {
        return tenants.save(new Tenant(TenantId.newId(),"Group test","client_"+UUID.randomUUID(),"hash",Instant.now())).id();
    }
    private HttpHeaders auth(TenantId tenant) {
        var headers=new HttpHeaders(); headers.setBearerAuth(tokens.issue(tenant,"test-client",List.of("channels:manage")).value());
        headers.setContentType(MediaType.APPLICATION_JSON); return headers;
    }
}
