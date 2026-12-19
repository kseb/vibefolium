import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { PortfolioApiService } from './portfolio-api.service';
import { SecurityTableQuery } from './portfolio-api.types';
import { SecurityTableComponent } from './security-table.component';

describe('SecurityTableComponent', () => {
  it('fetches only the requested page and applies search and sorting on the server', async () => {
    const getDatabaseSecurityTable = vi.fn((_workspace: string, _mode: string, query: SecurityTableQuery) => of({
      rows: [{ id: `row-${query.page}`, name: `Example ${query.page}`, tickerSymbol: 'TEST',
        isin: null, wkn: null, currency: 'EUR' }],
      page: query.page, size: query.size, totalElements: query.q ? 1 : 26, totalPages: query.q ? 1 : 2,
    }));
    await TestBed.configureTestingModule({
      imports: [SecurityTableComponent],
      providers: [provideRouter([]), { provide: PortfolioApiService, useValue: { getDatabaseSecurityTable } }],
    }).compileComponents();
    const fixture = TestBed.createComponent(SecurityTableComponent);
    fixture.componentRef.setInput('workspaceId', 'workspace');
    fixture.componentRef.setInput('mode', 'securities');
    fixture.componentRef.setInput('returnUrl', '/workspaces/workspace');
    fixture.detectChanges();
    await fixture.whenStable();

    expect(getDatabaseSecurityTable).toHaveBeenLastCalledWith('workspace', 'securities',
      { q: '', page: 0, size: 25, sort: 'NAME', direction: 'ASC' });
    fixture.nativeElement.querySelector('.pagination button:last-child').click();
    fixture.detectChanges();
    expect(getDatabaseSecurityTable).toHaveBeenLastCalledWith('workspace', 'securities',
      expect.objectContaining({ page: 1 }));
    expect(fixture.nativeElement.querySelector('tbody').textContent).toContain('Example 1');

    const input = fixture.nativeElement.querySelector('input[type="search"]') as HTMLInputElement;
    input.value = '  TEST  ';
    input.dispatchEvent(new Event('input'));
    fixture.nativeElement.querySelector('button[type="submit"]').click();
    fixture.detectChanges();
    expect(getDatabaseSecurityTable).toHaveBeenLastCalledWith('workspace', 'securities',
      expect.objectContaining({ q: 'TEST', page: 0 }));

    fixture.nativeElement.querySelectorAll('thead button')[1].click();
    fixture.detectChanges();
    expect(getDatabaseSecurityTable).toHaveBeenLastCalledWith('workspace', 'securities',
      expect.objectContaining({ q: 'TEST', page: 0, sort: 'TICKER', direction: 'ASC' }));
  });
});
