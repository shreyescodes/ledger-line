package dev.ledgerline.security;

import java.util.UUID;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/** Hands controllers the {@link Caller}, or only its tenant if they ask for {@link CurrentTenant}. */
public final class CallerArguments implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.getParameterType() == Caller.class
                || (parameter.getParameterType() == UUID.class
                        && parameter.hasParameterAnnotation(CurrentTenant.class));
    }

    @Override
    public Object resolveArgument(
            MethodParameter parameter,
            ModelAndViewContainer container,
            NativeWebRequest request,
            WebDataBinderFactory binders) {
        if (!(request.getAttribute(CallerFilter.CALLER, RequestAttributes.SCOPE_REQUEST) instanceof Caller caller)) {
            throw new IllegalStateException("an open endpoint has no caller: " + parameter.getExecutable());
        }
        return parameter.getParameterType() == Caller.class ? caller : caller.tenant();
    }
}
