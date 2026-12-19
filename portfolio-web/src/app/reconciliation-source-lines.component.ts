import { ChangeDetectionStrategy, Component, computed, input, signal } from '@angular/core';
import { ReconciliationFile } from './reconciliation-api.service';
import { UiTextPipe } from './ui-text.pipe';

@Component({
  selector: 'app-reconciliation-source-lines',
  imports: [UiTextPipe],
  templateUrl: './reconciliation-source-lines.component.html',
  styleUrl: './reconciliation-source-lines.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ReconciliationSourceLinesComponent {
  readonly file = input.required<ReconciliationFile>();
  protected readonly expanded = signal(false);
  protected readonly lineCount = computed(() => this.file().lineCount ?? this.file().lines.length);
  protected readonly csv = computed(() => {
    const { pdf, lines, csvHeaderLine } = this.file();
    if (pdf || !lines.some(line => line.cells)) return null;

    const header = lines.find(line => line.number === csvHeaderLine);
    const width = lines.reduce((max, line) => Math.max(max, line.cells?.length ?? 0), 1);
    return {
      header,
      columns: Array.from({ length: width }, (_, index) => header?.cells?.[index] ?? ''),
      rows: lines.filter(line => line !== header),
    };
  });
}
