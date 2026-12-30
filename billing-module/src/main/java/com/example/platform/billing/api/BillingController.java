package com.example.platform.billing.api;

import com.example.platform.billing.app.BillingProjectionService;
import com.example.platform.billing.domain.BillingState;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantGuard;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/billing")
public class BillingController {
    private final BillingProjectionService billingProjectionService;

    public BillingController(BillingProjectionService billingProjectionService) {
        this.billingProjectionService = billingProjectionService;
    }

    @GetMapping("/subjects/{subjectId}")
    public BillingState current(@PathVariable String subjectId,
            @RequestAttribute(name = "jwt.subject", required = false) String member) {
        String tenantId = TenantGuard.requireTenantId();
        if (member == null || member.isBlank()) {
            throw new PlatformException(CommonErrorCode.AUTHENTICATION_REQUIRED);
        }
        if (!member.equals(subjectId)) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION);
        }
        return billingProjectionService.currentState(PrincipalRef.tenantScoped(tenantId, PrincipalType.USER, member));
    }
}
