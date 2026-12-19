import { TestBed } from '@angular/core/testing';
import { I18nService } from './i18n.service';
import { ReconciliationFile } from './reconciliation-api.service';
import { ReconciliationSourceLinesComponent } from './reconciliation-source-lines.component';

function render(file: ReconciliationFile) {
  TestBed.configureTestingModule({ imports: [ReconciliationSourceLinesComponent] });
  const fixture = TestBed.createComponent(ReconciliationSourceLinesComponent);
  TestBed.inject(I18nService).preference.set('de');
  fixture.componentRef.setInput('file', file);
  fixture.detectChanges();
  const element: HTMLElement = fixture.nativeElement;
  const details = element.querySelector('details')!;
  details.open = true;
  details.dispatchEvent(new Event('toggle'));
  fixture.detectChanges();
  return element;
}

describe('Reconciliation source lines', () => {
  it('uses the detected CSV headings, keeping the original row numbers and cell boundaries', () => {
    const element = render({
      id: 'csv', name: 'statement.csv', pdf: false, hasReadableText: true, csvHeaderLine: 2, lineCount: 5,
      lines: [
        { number: 1, text: 'Statement', cells: ['Statement'] },
        { number: 2, text: 'Date | Note | Amount', cells: ['Date', 'Note', 'Amount'] },
        { number: 3, text: '2026-11-14 | A | B | ', cells: ['2026-11-14', 'A | B', ''] },
        { number: 4, text: '2026-11-15 | C | 1,00 | Extra', cells: ['2026-11-15', 'C', '1,00', 'Extra'] },
      ],
    });

    expect(Array.from(element.querySelectorAll('thead th'), cell => cell.textContent?.trim()))
      .toEqual(['#', 'Date', 'Note', 'Amount', 'Spalte 4']);
    const rows = element.querySelectorAll('tbody tr');
    expect(Array.from(rows, row => row.querySelector('th')?.textContent)).toEqual(['1', '3', '4']);
    expect(Array.from(rows[1].querySelectorAll('td'), cell => cell.textContent)).toEqual(['2026-11-14', 'A | B', '', '']);
    expect(element.textContent).toContain('Die Vorschau zeigt die ersten 4 von 5 Belegzeilen.');
  });

  it('renders PDF text with its whitespace and source line numbers', () => {
    const element = render({
      id: 'pdf', name: 'statement.pdf', pdf: true, hasReadableText: true, csvHeaderLine: 0, lineCount: 2,
      lines: [{ number: 1, text: 'Account statement' }, { number: 5, text: '  Closing balance    12,34 EUR' }],
    });

    expect(element.querySelector('table')).toBeNull();
    expect(element.querySelector('[aria-label="Extrahierter PDF-Text"]')).toBeTruthy();
    expect(Array.from(element.querySelectorAll('li'), line => line.getAttribute('value'))).toEqual(['1', '5']);
    expect(element.querySelector('li:last-child .line-text')?.textContent).toBe('  Closing balance    12,34 EUR');
  });
});
