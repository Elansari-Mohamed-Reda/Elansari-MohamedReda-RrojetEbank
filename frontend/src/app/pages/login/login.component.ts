import { Component, inject, signal } from '@angular/core';
import { AuthService } from '../../core/auth/auth.service';
import { ToastService } from '../../core/toast/toast.service';
import { copyText } from '../../core/utils/format';
import { IconComponent, IconName } from '../../shared/icon/icon.component';
import { LogoComponent } from '../../shared/logo/logo.component';

interface DemoAccount {
  role: string;
  name: string;
  username: string;
  password: string;
  note: string;
  icon: IconName;
  tone: 'client' | 'advisor';
}

@Component({
  selector: 'app-login',
  standalone: true,
  imports: [IconComponent, LogoComponent],
  templateUrl: './login.component.html',
  styleUrl: './login.component.css',
})
export class LoginComponent {
  protected readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);

  protected readonly signingIn = signal(false);

  protected readonly accounts: DemoAccount[] = [
    {
      role: 'Client',
      name: 'Amina El Idrissi',
      username: 'amina.client',
      password: 'Amina2026!',
      note: 'Submits on Web and Telegram, views only her own requests and notifications.',
      icon: 'user',
      tone: 'client',
    },
    {
      role: 'Advisor',
      name: 'Nadia Mansouri',
      username: 'nadia.advisor',
      password: 'Nadia2026!',
      note: 'Reviews the queue, decides requests and reads the Kafka-fed dashboard.',
      icon: 'shield',
      tone: 'advisor',
    },
    {
      role: 'Client',
      name: 'Youssef Benali',
      username: 'youssef.client',
      password: 'Youssef2026!',
      note: 'Second client used to prove data isolation between E-Bank customers.',
      icon: 'user',
      tone: 'client',
    },
  ];

  protected async signIn(): Promise<void> {
    if (this.signingIn()) {
      return;
    }
    this.signingIn.set(true);
    await this.auth.login();
    window.setTimeout(() => this.signingIn.set(false), 3500);
  }

  protected copyValue(label: string, value: string): void {
    void copyText(value).then((ok) => {
      if (ok) {
        this.toast.info(`${label} copied`, value);
      }
    });
  }
}
