import { HttpClient } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { Observable, tap } from 'rxjs';
import { NotificationItem } from './models';

@Injectable({ providedIn: 'root' })
export class NotificationApiService {
  private readonly http = inject(HttpClient);
  private readonly base = '/api/notifications';

  /** Shared unread counter used by the sidebar badge and the notifications page. */
  readonly unreadCount = signal(0);

  list(): Observable<NotificationItem[]> {
    return this.http.get<NotificationItem[]>(this.base);
  }

  refreshUnreadCount(): void {
    this.http.get<{ count: number }>(`${this.base}/unread-count`).subscribe({
      next: (response) => this.unreadCount.set(Number(response?.count ?? 0)),
      error: () => {
        // Keep the last known count; the shell polls again later.
      },
    });
  }

  markRead(id: string): Observable<NotificationItem> {
    return this.http.post<NotificationItem>(`${this.base}/${encodeURIComponent(id)}/read`, {}).pipe(
      tap(() => this.refreshUnreadCount()),
    );
  }

  markAllRead(): Observable<{ updated: number }> {
    return this.http.post<{ updated: number }>(`${this.base}/read-all`, {}).pipe(
      tap(() => this.unreadCount.set(0)),
    );
  }

  resetUnread(): void {
    this.unreadCount.set(0);
  }
}
