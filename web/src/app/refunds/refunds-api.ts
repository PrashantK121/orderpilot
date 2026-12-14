import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { firstValueFrom } from 'rxjs';

/** A return the customer can Confirm or Cancel (refund workflow). */
export interface RefundCard {
  workflowId: string;
  orderNumber: string;
  /** AWAITING_CUSTOMER, NOT_ELIGIBLE, CANCELLED, PENDING_APPROVAL, APPROVED, REJECTED, FAILED */
  status: string;
  refundInr: number | null;
  deductionInr: number | null;
  approvalRequired: boolean;
}

export interface RefundActionResult {
  reply: string;
  refund: RefundCard;
}

/** One row on the staff Approvals page. */
export interface ApprovalItem {
  workflowId: string;
  customerId: string;
  orderNumber: string;
  reason: string;
  status: string;
  orderTotalInr: number | null;
  deductionInr: number | null;
  refundInr: number | null;
  eligibility: string | null;
  policyFiles: string | null;
  decidedBy: string | null;
  decisionNote: string | null;
  createdAt: string;
}

@Injectable({ providedIn: 'root' })
export class RefundsApi {
  private readonly http = inject(HttpClient);

  confirm(workflowId: string): Promise<RefundActionResult> {
    return firstValueFrom(this.http.post<RefundActionResult>(`/api/refunds/${workflowId}/confirm`, {}));
  }

  cancel(workflowId: string): Promise<RefundActionResult> {
    return firstValueFrom(this.http.post<RefundActionResult>(`/api/refunds/${workflowId}/cancel`, {}));
  }

  pendingApprovals(): Promise<ApprovalItem[]> {
    return firstValueFrom(this.http.get<ApprovalItem[]>('/api/approvals'));
  }

  decide(workflowId: string, approve: boolean, note: string): Promise<ApprovalItem> {
    return firstValueFrom(
      this.http.post<ApprovalItem>(`/api/approvals/${workflowId}/decision`, { approve, note }),
    );
  }
}
