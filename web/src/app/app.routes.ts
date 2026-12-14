import { inject } from '@angular/core';
import { Routes } from '@angular/router';

import { Approvals } from './approvals/approvals';
import { AuthService } from './auth/auth.service';
import { Chat } from './chat/chat';
import { Documents } from './documents/documents';

export const routes: Routes = [
  { path: '', component: Chat },
  // UI convenience only; the API enforces ADMIN + documents.write itself
  { path: 'documents', component: Documents, canActivate: [() => inject(AuthService).isAdmin()] },
  { path: 'approvals', component: Approvals, canActivate: [() => inject(AuthService).isAdmin()] },
  { path: '**', redirectTo: '' },
];
