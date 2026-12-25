package com.ordershield.api.controller;

import com.ordershield.saga.domain.ResolutionTicket;
import com.ordershield.saga.domain.TicketStatus;
import com.ordershield.saga.service.ApprovalGateService;
import com.ordershield.saga.service.OrderQueryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;

@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final OrderQueryService orderQueryService;
    private final ApprovalGateService approvalGateService;

    public ApprovalController(OrderQueryService orderQueryService, ApprovalGateService approvalGateService) {
        this.orderQueryService = orderQueryService;
        this.approvalGateService = approvalGateService;
    }

    @GetMapping
    public List<ResolutionTicket> listApprovals(@RequestParam(required = false) TicketStatus status) {
        return orderQueryService.listTickets(Optional.ofNullable(status));
    }

    @GetMapping("/{id}")
    public ResolutionTicket getApproval(@PathVariable String id) {
        return orderQueryService.getTicket(id);
    }

    @PostMapping("/{id}/decide")
    @PreAuthorize("hasRole('OPS_LEAD')")
    public ResolutionTicket decide(
            @PathVariable String id,
            @Valid @RequestBody DecisionRequest request,
            Authentication authentication) {
        String reviewer = authentication != null ? authentication.getName() : "ops-lead@demo.com";
        boolean approve = "APPROVE".equalsIgnoreCase(request.decision())
                || "APPROVED".equalsIgnoreCase(request.decision());
        return approvalGateService.decideApproval(id, approve, reviewer, request.notes());
    }

    public record DecisionRequest(@NotNull String decision, String notes) {}
}
