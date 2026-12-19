import { WorkspaceFeatureApi } from './workspace-feature-api.service';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { of } from 'rxjs';

import { DatabaseWorkspaceComponent } from './database-workspace.component';
import { PortfolioApiService } from './portfolio-api.service';

describe('DatabaseWorkspaceComponent', () => {
  it('displays the supplied account balance, including zero and unavailable values', async () => {
    const api = {
      exportWorkspaceUrl: () => '/api/workspaces/workspace-1/export',
      getWorkspace: () => of({ name: 'Portfolio' }),
      getDatabaseClient: () => of({ baseCurrency: 'EUR', accountCount: 3, portfolioCount: 0, securityCount: 0 }),
      getDatabaseAccounts: () => of([
        { id: 'cash', name: 'Cash', currency: 'EUR', currentBalance: 950 },
        { id: 'zero', name: 'Empty', currency: 'EUR', currentBalance: 0 },
        { id: 'unknown', name: 'Unknown', currency: 'EUR', currentBalance: null },
      ]),
      getDatabasePortfolios: () => of([]),
      getDatabaseSecurityTable: vi.fn(() => of({ rows: [], page: 0, size: 25, totalElements: 0, totalPages: 0 })),
    };
    await TestBed.configureTestingModule({
      imports: [DatabaseWorkspaceComponent],
      providers: [provideRouter([]), { provide: WorkspaceFeatureApi, useValue: { options: () => of({ accounts: [] }) } }, { provide: PortfolioApiService, useValue: api },
        { provide: ActivatedRoute, useValue: { snapshot: {
          paramMap: convertToParamMap({ workspaceId: 'workspace-1' }),
        } } }],
    }).compileComponents();
    const fixture = TestBed.createComponent(DatabaseWorkspaceComponent);
    fixture.detectChanges();
    expect(api.getDatabaseSecurityTable).toHaveBeenCalledWith('workspace-1', 'securities',
      { q: '', page: 0, size: 25, sort: 'NAME', direction: 'ASC' });
    const rows = fixture.nativeElement.querySelectorAll('tbody tr');
    expect(rows[0].textContent).toContain('€950.00');
    expect(rows[1].textContent).toContain('€0.00');
    expect(rows[2].textContent).toContain('Unavailable');
    expect(fixture.nativeElement.textContent).not.toContain('Not yet migrated');
  });
});
