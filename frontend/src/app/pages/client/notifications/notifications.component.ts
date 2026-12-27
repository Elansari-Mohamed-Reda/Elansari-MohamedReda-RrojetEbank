import { Component, DestroyRef, OnInit, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { timer } from 'rxjs';
import { apiErrorMessage } from '../../../core/api/http-error';
import { NotificationItem } from '../../../core/api/models';
import { NotificationApiService } from '../../../core/api/notification-api.service';
import { ToastService } from '../../../core/toast/toast.service';
import { copyText, formatDateTime, formatRelative } from '../../../core/utils/format';
import { IconComponent } from '../../../shared/icon/icon.component';

type NotificationFilter = 'ALL' | 'UNREAD' | 'READ';

@Component({
  selector: 'app-notifications',
  standalone: true,
  imports: [RouterLink, IconComponent],
  templateUrl: './notifications.component.html',
  styleUrl: './notifications.component.css',
})
export class NotificationsComponent implements OnInit {
  private readonly notificationApi = inject(NotificationApiService);
  private readonly toast = inject(ToastService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly notifications = signal<NotificationItem[] | null>(null);
  protected readonly loading = signal(true);
  protected readonly refreshing = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly filter = signal<NotificationFilter>('ALL');
  protected readonly busyIds = signal<Set<string>>(new Set());
  protected readonly markingAll = signal(false);

  protected readonly counts = computed(() => {
    const list = this.notifications() ?? [];
    const unread = list.filter((item) => !item.read).length;
    return { ALL: list.length, UNREAD: unread, READ: list.length - unread };
  });

  protected readonly filtered = computed(() => {
    const list = [...(this.notifications() ?? [])].sort(
      (a, b) => new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime(),
    );
    const filter = this.filter();
    if (filter === 'UNREAD') {
      return list.filter((item) => !item.read);
    }
    if (filter === 'READ') {
      return list.filter((item) => item.read);
    }
    return list;
  });

  protected readonly tabs: Array<{ id: NotificationFilter; label: string }> = [
    { id: 'ALL', label: 'All' },
    { id: 'UNREAD', label: 'Unread' },
    { id: 'READ', label: 'Read' },
  ];

  ngOnInit(): void {
    this.load(false);
    timer(12000, 12000)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.load(true));
  }

  protected load(silent: boolean): void {
    if (silent) {
      this.refreshing.set(true);
    } else {
      this.loading.set(true);
    }
    this.notificationApi.list().subscribe({
      next: (items) => {
        this.notifications.set(items);
        this.loading.set(false);
        this.refreshing.set(false);
        this.error.set(null);
        this.notificationApi.unreadCount.set(items.filter((item) => !item.read).length);
      },
      error: (err) => {
        this.loading.set(false);
        this.refreshing.set(false);
        if (!silent || this.notifications() === null) {
          this.error.set(apiErrorMessage(err, 'Your notifications could not be loaded.'));
          if (this.notifications() === null) {
            this.notifications.set([]);
          }
        }
      },
    });
  }

  protected setFilter(filter: NotificationFilter): void {
    this.filter.set(filter);
  }

  protected markRead(item: NotificationItem): void {
    if (item.read || this.busyIds().has(item.id)) {
      return;
    }
    this.busyIds.update((ids) => new Set(ids).add(item.id));
    this.notificationApi.markRead(item.id).subscribe({
      next: (updated) => {
        this.notifications.update((list) =>
          (list ?? []).map((note) => (note.id === updated.id ? updated : note)),
        );
        this.busyIds.update((ids) => {
          const copy = new Set(ids);
          copy.delete(item.id);
          return copy;
        });
      },
      error: (err) => {
        this.busyIds.update((ids) => {
          const copy = new Set(ids);
          copy.delete(item.id);
          return copy;
        });
        this.toast.error('Could not mark notification as read', apiErrorMessage(err));
      },
    });
  }

  protected markAllRead(): void {
    if (this.markingAll() || this.counts().UNREAD === 0) {
      return;
    }
    this.markingAll.set(true);
    this.notificationApi.markAllRead().subscribe({
      next: (response) => {
        const now = new Date().toISOString();
        this.notifications.update((list) =>
          (list ?? []).map((note) => (note.read ? note : { ...note, read: true, readAt: now })),
        );
        this.markingAll.set(false);
        this.toast.success(
          'All caught up',
          `${response.updated} notification${response.updated === 1 ? '' : 's'} marked as read.`,
        );
      },
      error: (err) => {
        this.markingAll.set(false);
        this.toast.error('Could not mark all as read', apiErrorMessage(err));
      },
    });
  }

  protected copyEventId(eventId: string): void {
    void copyText(eventId).then((ok) => {
      if (ok) {
        this.toast.info('Event ID copied', eventId);
      }
    });
  }

  protected shortEventId(eventId: string): string {
    if (!eventId) {
      return '—';
    }
    return eventId.length > 18 ? `${eventId.slice(0, 8)}…${eventId.slice(-6)}` : eventId;
  }

  protected readonly formatDateTime = formatDateTime;
  protected readonly formatRelative = formatRelative;
}
