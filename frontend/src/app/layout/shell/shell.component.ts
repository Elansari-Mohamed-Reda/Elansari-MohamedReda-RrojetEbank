import { Component, computed, inject, signal } from '@angular/core';
import { NavigationEnd, Router, RouterLink, RouterOutlet } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { filter, timer } from 'rxjs';
import { NotificationApiService } from '../../core/api/notification-api.service';
import { AuthService } from '../../core/auth/auth.service';
import { formatDateLong, initials } from '../../core/utils/format';
import { IconComponent, IconName } from '../../shared/icon/icon.component';
import { LogoComponent } from '../../shared/logo/logo.component';

interface NavItem {
  label: string;
  route: string;
  icon: IconName;
  badge?: 'notifications';
}

@Component({
  selector: 'app-shell',
  standalone: true,
  imports: [RouterOutlet, RouterLink, IconComponent, LogoComponent],
  templateUrl: './shell.component.html',
  styleUrl: './shell.component.css',
})
export class ShellComponent {
  protected readonly auth = inject(AuthService);
  protected readonly notifications = inject(NotificationApiService);
  private readonly router = inject(Router);

  protected readonly sidebarOpen = signal(false);
  protected readonly currentUrl = signal(this.router.url.split('?')[0]);
  protected readonly now = signal(new Date());

  protected readonly navItems = computed<NavItem[]>(() => {
    if (this.auth.isAdvisor()) {
      return [
        { label: 'Advisor desk', route: '/app/advisor', icon: 'chart' },
        { label: 'Event ledger', route: '/app/advisor/events', icon: 'stream' },
      ];
    }
    return [
      { label: 'Overview', route: '/app/overview', icon: 'grid' },
      { label: 'New request', route: '/app/requests/new', icon: 'plus' },
      { label: 'My requests', route: '/app/requests', icon: 'list' },
      { label: 'Telegram channel', route: '/app/telegram', icon: 'telegram' },
      { label: 'Notifications', route: '/app/notifications', icon: 'bell', badge: 'notifications' },
    ];
  });

  protected readonly sectionTitle = computed(() => {
    const url = this.currentUrl();
    if (url.startsWith('/app/advisor/events')) {
      return 'Event ledger';
    }
    if (url.startsWith('/app/advisor')) {
      return 'Advisor desk';
    }
    if (url.startsWith('/app/overview')) {
      return 'Overview';
    }
    if (url.startsWith('/app/requests/new')) {
      return 'New credit request';
    }
    if (url.startsWith('/app/requests/')) {
      return 'Request details';
    }
    if (url.startsWith('/app/requests')) {
      return 'My requests';
    }
    if (url.startsWith('/app/telegram')) {
      return 'Telegram channel';
    }
    if (url.startsWith('/app/notifications')) {
      return 'Notifications';
    }
    return 'Lumen E-Bank';
  });

  protected readonly spaceLabel = computed(() =>
    this.auth.isAdvisor() ? 'Advisor space' : 'Client space',
  );
  protected readonly roleLabel = computed(() => (this.auth.isAdvisor() ? 'Advisor' : 'Client'));
  protected readonly todayLabel = computed(() => formatDateLong(this.now()));
  protected readonly userInitials = computed(() =>
    initials(this.auth.fullName(), (this.auth.profile()?.username ?? 'LB').slice(0, 2)),
  );

  constructor() {
    this.router.events
      .pipe(
        filter((event): event is NavigationEnd => event instanceof NavigationEnd),
        takeUntilDestroyed(),
      )
      .subscribe((event) => {
        this.currentUrl.set(event.urlAfterRedirects.split('?')[0]);
        this.sidebarOpen.set(false);
      });

    timer(0, 15_000)
      .pipe(takeUntilDestroyed())
      .subscribe(() => {
        if (this.auth.isClient() && this.auth.authenticated()) {
          this.notifications.refreshUnreadCount();
        }
      });

    timer(0, 30_000)
      .pipe(takeUntilDestroyed())
      .subscribe(() => this.now.set(new Date()));
  }

  protected isActive(route: string): boolean {
    const url = this.currentUrl();
    if (route === '/app/requests') {
      return (
        url === '/app/requests' || (url.startsWith('/app/requests/') && !url.startsWith('/app/requests/new'))
      );
    }
    if (route === '/app/advisor') {
      return url === '/app/advisor' || url === '/app/advisor/';
    }
    return url === route || url.startsWith(route + '/');
  }

  protected closeSidebar(): void {
    this.sidebarOpen.set(false);
  }

  protected signOut(): void {
    this.auth.logout();
  }
}
