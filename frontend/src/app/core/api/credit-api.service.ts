import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import {
  CreateCreditRequestPayload,
  CreditChannel,
  CreditRequest,
  CreditStatus,
  DecisionPayload,
  LinkCodeResponse,
  TelegramLinkStatus,
} from './models';

@Injectable({ providedIn: 'root' })
export class CreditApiService {
  private readonly http = inject(HttpClient);
  private readonly base = '/api/credit';

  listRequests(filters?: { status?: CreditStatus | ''; channel?: CreditChannel | '' }): Observable<CreditRequest[]> {
    let params = new HttpParams();
    if (filters?.status) {
      params = params.set('status', filters.status);
    }
    if (filters?.channel) {
      params = params.set('channel', filters.channel);
    }
    return this.http.get<CreditRequest[]>(`${this.base}/requests`, { params });
  }

  getRequest(reference: string): Observable<CreditRequest> {
    return this.http.get<CreditRequest>(`${this.base}/requests/${encodeURIComponent(reference)}`);
  }

  createRequest(payload: CreateCreditRequestPayload, idempotencyKey: string): Observable<CreditRequest> {
    const headers = new HttpHeaders({ 'Idempotency-Key': idempotencyKey });
    return this.http.post<CreditRequest>(`${this.base}/requests`, payload, { headers });
  }

  decide(reference: string, payload: DecisionPayload): Observable<CreditRequest> {
    return this.http.post<CreditRequest>(
      `${this.base}/requests/${encodeURIComponent(reference)}/decision`,
      payload,
    );
  }

  createTelegramLinkCode(): Observable<LinkCodeResponse> {
    return this.http.post<LinkCodeResponse>(`${this.base}/telegram/link-codes`, {});
  }

  getTelegramStatus(): Observable<TelegramLinkStatus> {
    return this.http.get<TelegramLinkStatus>(`${this.base}/telegram/status`);
  }

  unlinkTelegram(): Observable<void> {
    return this.http.delete<void>(`${this.base}/telegram/link`);
  }
}
