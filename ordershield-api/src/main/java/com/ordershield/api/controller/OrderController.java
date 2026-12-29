package com.ordershield.api.controller;

import com.ordershield.api.security.JwtService;
import com.ordershield.api.security.OrderAccessGuard;
import com.ordershield.saga.domain.OrderRecord;
import com.ordershield.saga.domain.OrderTimeline;
import com.ordershield.saga.domain.PolicyRecord;
import com.ordershield.saga.domain.ReturnWindowCheck;
import com.ordershield.saga.domain.SagaEventRecord;
import com.ordershield.saga.domain.UserRole;
import com.ordershield.saga.service.OrderQueryService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;

@RestController
@RequestMapping("/api")
public class OrderController {

    private final OrderQueryService orderQueryService;
    private final OrderAccessGuard accessGuard;

    public OrderController(OrderQueryService orderQueryService, OrderAccessGuard accessGuard) {
        this.orderQueryService = orderQueryService;
        this.accessGuard = accessGuard;
    }

    @GetMapping("/orders")
    public List<OrderRecord> listOrders(
            @RequestParam(required = false) String sagaStatus,
            Authentication authentication) {
        Optional<String> customerScope = Optional.empty();
        if (authentication != null && authentication.getDetails() instanceof JwtService.JwtPrincipal p
                && p.role() == UserRole.CUSTOMER) {
            customerScope = Optional.of(p.userId());
        }
        return orderQueryService.listOrders(
                customerScope,
                Optional.ofNullable(sagaStatus).filter(s -> !s.isBlank())
        );
    }

    @GetMapping("/orders/{orderId}")
    public OrderRecord getOrder(@PathVariable String orderId, Authentication authentication) {
        accessGuard.check(orderId, authentication);
        return orderQueryService.getOrder(orderId);
    }

    @GetMapping("/orders/{orderId}/timeline")
    public OrderTimeline getTimeline(@PathVariable String orderId, Authentication authentication) {
        accessGuard.check(orderId, authentication);
        return orderQueryService.getOrderTimeline(orderId);
    }

    @GetMapping("/orders/{orderId}/saga")
    public List<SagaEventRecord> inspectSaga(@PathVariable String orderId, Authentication authentication) {
        accessGuard.check(orderId, authentication);
        return orderQueryService.inspectSagaEvents(orderId);
    }

    @GetMapping("/orders/{orderId}/return-window")
    public ReturnWindowCheck verifyReturnWindow(@PathVariable String orderId, Authentication authentication) {
        accessGuard.check(orderId, authentication);
        return orderQueryService.verifyReturnWindow(orderId);
    }

    @GetMapping("/policies")
    public List<PolicyRecord> listPolicies() {
        return orderQueryService.listPolicies();
    }
}
