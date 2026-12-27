import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { DashboardResponse, EventLogItem, ProjectionStatus, RequestTimeline } from './models';

@Injectable({ providedIn: 'root' })
export class InsightApiService {
  private readonly http = inject(HttpClient);
  private readonly base = '/api/insights';

  dashboard(from?: string | null, to?: string | null): Observable<DashboardResponse> {
    let params = new HttpParams();
    if (from) {
      params = params.set('from', from);
    }
    if (to) {
      params = params.set('to', to);
    }
    return this.http.get<DashboardResponse>(`${this.base}/dashboard`, { params });
  }

  recentEvents(limit = 50): Observable<EventLogItem[]> {
    const params = new HttpParams().set('limit', String(limit));
    return this.http.get<EventLogItem[]>(`${this.base}/events`, { params });
  }

  timeline(reference: string): Observable<RequestTimeline> {
    return this.http.get<RequestTimeline>(
      `${this.base}/requests/${encodeURIComponent(reference)}/timeline`,
    );
  }

  status(): Observable<ProjectionStatus> {
    return this.http.get<ProjectionStatus>(`${this.base}/status`);
  }
}
