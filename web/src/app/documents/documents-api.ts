import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { firstValueFrom } from 'rxjs';

export interface DocumentInfo {
  id: string;
  fileName: string;
  category: string;
  sizeBytes: number;
  chunkCount: number;
  uploadedAt: string;
}

@Injectable({ providedIn: 'root' })
export class DocumentsApi {
  private readonly http = inject(HttpClient);

  list(): Promise<DocumentInfo[]> {
    return firstValueFrom(this.http.get<DocumentInfo[]>('/api/documents'));
  }

  upload(file: File, category: string): Promise<DocumentInfo> {
    const form = new FormData();
    form.append('file', file);
    form.append('category', category);
    return firstValueFrom(this.http.post<DocumentInfo>('/api/documents', form));
  }

  delete(id: string): Promise<void> {
    return firstValueFrom(this.http.delete<void>(`/api/documents/${id}`));
  }
}
