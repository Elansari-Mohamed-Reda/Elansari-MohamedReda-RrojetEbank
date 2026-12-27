import { Component, OnInit, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { IconComponent } from '../../shared/icon/icon.component';
import { LogoComponent } from '../../shared/logo/logo.component';

@Component({
  selector: 'app-callback',
  standalone: true,
  imports: [IconComponent, LogoComponent],
  templateUrl: './callback.component.html',
  styleUrl: './callback.component.css',
})
export class CallbackComponent implements OnInit {
  protected readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  protected readonly failed = signal(false);

  ngOnInit(): void {
    window.setTimeout(() => {
      this.auth.refreshState();
      if (this.auth.authenticated()) {
        void this.router.navigateByUrl(this.auth.homeRoute(), { replaceUrl: true });
        return;
      }
      this.failed.set(true);
    }, 120);
  }

  protected retry(): void {
    void this.router.navigateByUrl('/login', { replaceUrl: true });
  }
}
