import { DatePipe, DecimalPipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';

import { CATEGORIES } from '../categories';
import { DocumentInfo, DocumentsApi } from './documents-api';

@Component({
  selector: 'app-documents',
  imports: [FormsModule, DatePipe, DecimalPipe],
  templateUrl: './documents.html',
  styleUrl: './documents.scss',
  standalone: true,
})
export class Documents implements OnInit {
  private readonly api = inject(DocumentsApi);

  readonly categories = CATEGORIES;
  readonly documents = signal<DocumentInfo[]>([]);
  readonly uploading = signal(false);
  readonly error = signal<string | null>(null);

  file: File | null = null;
  category: string = CATEGORIES[0].value;

  async ngOnInit(): Promise<void> {
    await this.refresh();
  }

  onFile(event: Event): void {
    this.file = (event.target as HTMLInputElement).files?.[0] ?? null;
  }

  async upload(input: HTMLInputElement): Promise<void> {
    if (!this.file) return;
    this.error.set(null);
    this.uploading.set(true);
    try {
      await this.api.upload(this.file, this.category);
      this.file = null;
      input.value = '';
      await this.refresh();
    } catch (e) {
      this.error.set(this.messageOf(e));
    } finally {
      this.uploading.set(false);
    }
  }

  async remove(doc: DocumentInfo): Promise<void> {
    if (!confirm(`Delete ${doc.fileName}? Its chunks are removed from the vector store.`)) return;
    try {
      await this.api.delete(doc.id);
      await this.refresh();
    } catch (e) {
      this.error.set(this.messageOf(e));
    }
  }

  labelOf(value: string): string {
    return CATEGORIES.find((c) => c.value === value)?.label ?? value;
  }

  private async refresh(): Promise<void> {
    try {
      this.documents.set(await this.api.list());
    } catch (e) {
      this.error.set(this.messageOf(e));
    }
  }

  /** Spring returns ProblemDetail JSON: { title, detail, status } */
  private messageOf(e: unknown): string {
    if (e instanceof HttpErrorResponse) {
      return e.error?.detail ?? e.error?.title ?? `Request failed (HTTP ${e.status})`;
    }
    return 'Something went wrong';
  }
}
