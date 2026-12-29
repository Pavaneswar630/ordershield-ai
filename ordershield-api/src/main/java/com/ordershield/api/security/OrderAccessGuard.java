package com.ordershield.api.security;

import com.ordershield.saga.domain.OrderRecord;
import com.ordershield.saga.domain.UserRole;
import com.ordershield.saga.exception.ResourceNotFoundException;
import com.ordershield.saga.service.OrderQueryService;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/** Customers may only reach their own orders. Staff roles may reach any order. */
@Component
public class OrderAccessGuard {

    private final OrderQueryService orderQueryService;

    public OrderAccessGuard(OrderQueryService orderQueryService) {
        this.orderQueryService = orderQueryService;
    }

    public void check(String orderId, Authentication authentication) {
        if (authentication == null
                || !(authentication.getDetails() instanceof JwtService.JwtPrincipal p)) {
            throw new ResourceNotFoundException("Order not found: " + orderId);
        }
        if (p.role() != UserRole.CUSTOMER) {
            return;
        }
        OrderRecord order = orderQueryService.getOrder(orderId);
        if (!order.customerId().equals(p.userId())) {
            // Same answer as a missing order, so order IDs cannot be probed.
            throw new ResourceNotFoundException("Order not found: " + orderId);
        }
    }
}
