import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { BotInfo, SimulatorReply } from './models';

/**
 * Talks to the telegram-mcp-bot service through the gateway (/api/bot/**).
 * The sandbox endpoint executes the same conversation state machine and MCP tool
 * calls as a real Telegram chat; only the transport differs.
 */
@Injectable({ providedIn: 'root' })
export class BotApiService {
  private readonly http = inject(HttpClient);
  private readonly base = '/api/bot';

  info(): Observable<BotInfo> {
    return this.http.get<BotInfo>(`${this.base}/info`);
  }

  send(chatId: string, text: string): Observable<SimulatorReply> {
    return this.http.post<SimulatorReply>(`${this.base}/simulator/messages`, { chatId, text });
  }
}
