package dev.ledgerline.testsupport.tenant;

import dev.ledgerline.common.tenant.TenantScope;
import java.lang.reflect.Method;
import java.util.UUID;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.junit.platform.commons.support.AnnotationSupport;

/**
 * Runs each test, with its {@code @BeforeEach} and {@code @AfterEach} methods, in the scope of a
 * fresh tenant: the way a request or an event is handled. Ask for it with {@link TenantScope#current()}.
 *
 * <p>What doesn't belong to one tenant, such as a cleanup job, goes in {@link Unscoped}. A test that
 * binds its own tenants is marked {@link WithoutTenant}.
 */
public final class TenantPerTest implements InvocationInterceptor {

    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(TenantPerTest.class);

    @Override
    public void interceptBeforeEachMethod(
            Invocation<Void> invocation, ReflectiveInvocationContext<Method> method, ExtensionContext context)
            throws Throwable {
        inScope(invocation, context);
    }

    @Override
    public void interceptTestMethod(
            Invocation<Void> invocation, ReflectiveInvocationContext<Method> method, ExtensionContext context)
            throws Throwable {
        inScope(invocation, context);
    }

    @Override
    public void interceptTestTemplateMethod(
            Invocation<Void> invocation, ReflectiveInvocationContext<Method> method, ExtensionContext context)
            throws Throwable {
        inScope(invocation, context);
    }

    @Override
    public void interceptAfterEachMethod(
            Invocation<Void> invocation, ReflectiveInvocationContext<Method> method, ExtensionContext context)
            throws Throwable {
        inScope(invocation, context);
    }

    private static void inScope(Invocation<Void> invocation, ExtensionContext context) throws Throwable {
        if (AnnotationSupport.isAnnotated(context.getTestMethod(), WithoutTenant.class)
                || AnnotationSupport.isAnnotated(context.getTestClass(), WithoutTenant.class)) {
            invocation.proceed();
            return;
        }
        UUID tenant = context.getStore(NAMESPACE).computeIfAbsent("tenant", key -> UUID.randomUUID(), UUID.class);
        TenantScope.<Void, Throwable>call(tenant, invocation::proceed);
    }
}
