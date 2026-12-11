import { Routes } from '@angular/router';

import { Chat } from './chat/chat';
import { Documents } from './documents/documents';

export const routes: Routes = [
  { path: '', component: Chat },
  { path: 'documents', component: Documents },
  { path: '**', redirectTo: '' },
];
