import { Routes } from '@angular/router';
import {
  authGuard,
  guestGuard,
  homeRedirectGuard,
  roleGuard,
  rootRedirectGuard,
} from './core/auth/auth.guards';

export const routes: Routes = [
  {
    path: '',
    pathMatch: 'full',
    canActivate: [rootRedirectGuard],
    children: [],
  },
  {
    path: 'login',
    title: 'Sign in · Lumen E-Bank',
    canActivate: [guestGuard],
    loadComponent: () => import('./pages/login/login.component').then((m) => m.LoginComponent),
  },
  {
    path: 'callback',
    title: 'Signing in · Lumen E-Bank',
    loadComponent: () => import('./pages/callback/callback.component').then((m) => m.CallbackComponent),
  },
  {
    path: 'app',
    canActivate: [authGuard],
    loadComponent: () => import('./layout/shell/shell.component').then((m) => m.ShellComponent),
    children: [
      { path: '', pathMatch: 'full', canActivate: [homeRedirectGuard], children: [] },
      {
        path: 'overview',
        title: 'Overview · Lumen E-Bank',
        canActivate: [roleGuard('CLIENT')],
        loadComponent: () => import('./pages/client/overview/overview.component').then((m) => m.OverviewComponent),
      },
      {
        path: 'requests',
        title: 'My requests · Lumen E-Bank',
        canActivate: [roleGuard('CLIENT')],
        loadComponent: () => import('./pages/client/requests/requests.component').then((m) => m.RequestsComponent),
      },
      {
        path: 'requests/new',
        title: 'New credit request · Lumen E-Bank',
        canActivate: [roleGuard('CLIENT')],
        loadComponent: () =>
          import('./pages/client/new-request/new-request.component').then((m) => m.NewRequestComponent),
      },
      {
        path: 'requests/:reference',
        title: 'Request details · Lumen E-Bank',
        canActivate: [roleGuard('CLIENT')],
        loadComponent: () =>
          import('./pages/client/request-detail/request-detail.component').then((m) => m.RequestDetailComponent),
      },
      {
        path: 'telegram',
        title: 'Telegram channel · Lumen E-Bank',
        canActivate: [roleGuard('CLIENT')],
        loadComponent: () => import('./pages/client/telegram/telegram.component').then((m) => m.TelegramComponent),
      },
      {
        path: 'notifications',
        title: 'Notifications · Lumen E-Bank',
        canActivate: [roleGuard('CLIENT')],
        loadComponent: () =>
          import('./pages/client/notifications/notifications.component').then((m) => m.NotificationsComponent),
      },
      {
        path: 'advisor',
        title: 'Advisor desk · Lumen E-Bank',
        canActivate: [roleGuard('ADVISOR')],
        loadComponent: () => import('./pages/advisor/desk/desk.component').then((m) => m.DeskComponent),
      },
      {
        path: 'advisor/events',
        title: 'Event ledger · Lumen E-Bank',
        canActivate: [roleGuard('ADVISOR')],
        loadComponent: () => import('./pages/advisor/events/events.component').then((m) => m.EventsComponent),
      },
    ],
  },
  {
    path: '**',
    canActivate: [rootRedirectGuard],
    children: [],
  },
];
