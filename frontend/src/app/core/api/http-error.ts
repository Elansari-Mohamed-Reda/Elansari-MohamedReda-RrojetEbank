import { HttpErrorResponse } from '@angular/common/http';
import { ApiErrorBody } from './models';

export function apiErrorMessage(error: unknown, fallback = 'Something went wrong. Please try again.'): string {
  if (error instanceof HttpErrorResponse) {
    if (error.status === 0) {
      return 'Cannot reach the Lumen API gateway. Make sure the backend stack is running.';
    }
    const body = error.error as ApiErrorBody | string | null;
    if (body && typeof body === 'object') {
      if (typeof body.message === 'string' && body.message.trim()) {
        return body.message;
      }
      if (body.fieldErrors) {
        const first = Object.values(body.fieldErrors).find((value) => !!value);
        if (first) {
          return first;
        }
      }
    }
    if (typeof body === 'string' && body.trim() && error.status < 500 && !body.trim().startsWith('<')) {
      return body.trim();
    }
    switch (error.status) {
      case 401:
        return 'Your session has expired or is not valid. Please sign in again.';
      case 403:
        return 'Your account is not allowed to perform this action.';
      case 404:
        return 'The requested resource was not found.';
      case 409:
        return 'This action conflicts with the current state. Refresh and try again.';
      case 502:
      case 503:
      case 504:
        return 'A Lumen service is temporarily unavailable. Please try again in a moment.';
      default:
        return fallback;
    }
  }
  return fallback;
}

export function apiErrorStatus(error: unknown): number | null {
  return error instanceof HttpErrorResponse ? error.status : null;
}
