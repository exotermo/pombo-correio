package io.messager.core.application;

import io.messager.core.domain.ContactId;
import io.messager.core.domain.ContactScope;
import io.messager.core.domain.TenantId;
import java.util.Set;

public interface ContactScopeRepository {
    Set<ContactScope> find(ContactId contactId, TenantId tenantId);
    Set<ContactScope> replace(ContactId contactId, TenantId tenantId, Set<ContactScope> scopes);
}
