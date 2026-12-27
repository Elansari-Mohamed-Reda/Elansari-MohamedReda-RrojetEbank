import { Component, inject } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { AuthService } from './core/auth/auth.service';
import { ToastHostComponent } from './core/toast/toast-host.component';
import { LogoComponent } from './shared/logo/logo.component';

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [RouterOutlet, ToastHostComponent, LogoComponent],
  template: `
    @if (auth.ready()) {
      <router-outlet />
    } @else {
      <div class="boot">
        <app-logo />
        <span class="spinner"></span>
        <p>Warming up your banking space…</p>
      </div>
    }
    <app-toast-host />
  `,
  styles: [
    `
      .boot {
        min-height: 100vh;
        display: flex;
        flex-direction: column;
        align-items: center;
        justify-content: center;
        gap: 18px;
        color: var(--muted);
        font-weight: 600;
      }
    `,
  ],
})
export class AppComponent {
  protected readonly auth = inject(AuthService);
}
