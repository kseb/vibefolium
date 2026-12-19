import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';

import { InstanceStatusComponent } from './instance-status.component';
import { InstanceStatus } from './portfolio-api.types';

describe('InstanceStatusComponent', () => {
  const endpoint = '/api/admin/status';
  const timestamp = '2026-11-17T11:20:00Z';
  const counts = { portfolios: 1, securities: 3, transactions: 42, estimatedBytes: 2_500_000 };
  const report: InstanceStatus = {
    inventory: {
      state: 'STALE',
      snapshotAt: timestamp,
      totals: { users: 2, workspaces: 1, portfolios: 1, securities: 3, transactions: 42,
        databaseBytes: 1_300_000_000, pendingDeletions: 1 },
      users: [
        { id: 'one', displayName: 'Local member', email: 'member@example.test', lastLoginAt: timestamp,
          missingSince: timestamp, counts, workspaces: [{ id: 'workspace', name: 'Retirement', counts }] },
        { id: 'two', displayName: 'New member', email: null, lastLoginAt: timestamp, missingSince: null,
          counts: null, workspaces: [{ id: 'new', name: 'New portfolio', counts: null }] },
      ],
    },
    jobs: [{
      job: 'CSV_SESSIONS', state: 'FAILED', lastStartedAt: timestamp, lastFinishedAt: timestamp,
      lastSuccessAt: null, durationMs: 123, removed: 0, errors: 1,
    }],
    quotes: {
      activity: [{ kind: 'HISTORICAL', stored: 19, succeeded: 2, failed: 1,
        lastAttemptAt: timestamp, lastStoredAt: timestamp }],
      lastScheduledRunAt: timestamp,
      issueCount: 1,
      affectedSecurities: 1,
      issues: [{ workspace: 'Retirement', security: 'Example Fund', ticker: 'EXM.DE', kind: 'HISTORICAL',
        source: 'SCHEDULED', problem: 'NO_DATA', lastPriceDate: '2026-11-16', failedAt: timestamp }],
    },
  };

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [InstanceStatusComponent],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });
  });

  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('shows stale measurements, data sizes and the outcome of cleanup jobs', () => {
    const fixture = TestBed.createComponent(InstanceStatusComponent);
    fixture.detectChanges();
    const root: HTMLElement = fixture.nativeElement;
    expect(root.textContent).toContain('Loading system status');
    TestBed.inject(HttpTestingController).expectOne(endpoint).flush(report);
    fixture.detectChanges();
    expect(root.textContent).toContain('The inventory measurement is out of date.');
    expect(root.textContent).toContain('1.3 GB');
    expect(root.querySelector('details summary')?.textContent).toContain('2.5 MB');
    expect(root.querySelector('details')?.open).toBe(false);
    expect(root.textContent).toContain('Retirement');
    expect(root.textContent).toContain('Deletion pending since');
    expect(root.textContent).toContain('Not measured yet');
    expect(root.textContent).toContain('Completed with errors');
    expect([...root.querySelectorAll('#cleanup-heading + div tbody td.numeric')].map(cell => cell.textContent))
      .toEqual(['123 ms', '0', '1']);
    expect([...root.querySelectorAll('[aria-labelledby="quotes-heading"] tbody td.numeric')].map(cell => cell.textContent))
      .toEqual(['19', '2', '1']);
    expect(root.textContent).toContain('Example Fund');
    expect(root.textContent).toContain('EXM.DE');
    expect(root.textContent).toContain('No usable quotes returned');
  });

  it('shows an error from the status API and reloads on demand', () => {
    const fixture = TestBed.createComponent(InstanceStatusComponent);
    const http = TestBed.inject(HttpTestingController);
    http.expectOne(endpoint).flush(null, { status: 503, statusText: 'Unavailable' });
    fixture.detectChanges();
    const root: HTMLElement = fixture.nativeElement;
    expect(root.querySelector('[role="alert"]')?.textContent).toContain('could not be refreshed');
    root.querySelector('button')?.click();
    http.expectOne(endpoint).flush(report);
    fixture.detectChanges();
    expect(root.querySelector('[role="alert"]')).toBeNull();
  });

  it('clears personal data when the server revokes access during a refresh', () => {
    const router = TestBed.inject(Router);
    vi.spyOn(router, 'navigateByUrl').mockResolvedValue(true);
    const fixture = TestBed.createComponent(InstanceStatusComponent);
    const http = TestBed.inject(HttpTestingController);
    http.expectOne(endpoint).flush(report);
    fixture.componentInstance.refresh();
    http.expectOne(endpoint).flush(null, { status: 403, statusText: 'Forbidden' });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('member@example.test');
    expect(router.navigateByUrl).toHaveBeenCalledWith('/', { replaceUrl: true });
  });
});
