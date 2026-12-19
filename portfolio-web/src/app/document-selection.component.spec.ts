import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { of, throwError } from 'rxjs';

import { DocumentSelectionComponent } from './document-selection.component';
import { PortfolioApiService } from './portfolio-api.service';
import { WorkspaceInfo } from './portfolio-api.types';
import { AuthService } from './auth.service';

describe('DocumentSelectionComponent', () => {
  async function configure(workspaces: WorkspaceInfo[] = [], importFailure?: HttpErrorResponse, canViewStatus = false) {
    const imported = {
      workspace: workspace('imported', 'Imported portfolio'),
      validation: { baseCurrency: 'EUR', accountCount: 5, portfolioCount: 3, securityCount: 42, taxonomyCount: 4 },
      report: { areas: [] },
    };
    const api = {
      getWorkspaces: vi.fn(() => of(workspaces)),
      createWorkspace: vi.fn(() => of(workspace('empty', 'Empty portfolio'))),
      importPortfolio: vi.fn(() => importFailure ? throwError(() => importFailure) : of(imported)),
      deleteWorkspace: vi.fn((id: string) => {
        workspaces = workspaces.filter(entry => entry.id !== id);
        return of(undefined);
      }),
    };
    await TestBed.configureTestingModule({
      imports: [DocumentSelectionComponent],
      providers: [
        { provide: PortfolioApiService, useValue: api },
        provideRouter([]),
        { provide: AuthService, useValue: { user: () => ({ displayName: 'Test User', canViewStatus }), logout: vi.fn() } },
      ],
    }).compileComponents();
    const router = TestBed.inject(Router);
    vi.spyOn(router, 'navigate').mockResolvedValue(true);
    return { fixture: TestBed.createComponent(DocumentSelectionComponent), api, router };
  }

  it('shows the empty state and both creation paths', async () => {
    const { fixture } = await configure(); fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('No portfolios yet');
    expect(text).toContain('Create portfolio');
    expect(text).toContain('Import file');
    expect(text).not.toContain('XML_LEGACY');
    expect(fixture.nativeElement.querySelector('a[href="/admin/status"]')).toBeNull();
  });

  it('keeps the language control and omits the system status from the account menu', async () => {
    const { fixture } = await configure([], undefined, true);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.account-panel a[href="/admin/status"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('.account-panel app-language-control')).not.toBeNull();
  });

  it('puts creation and import above the list and links directly to the portfolio', async () => {
    const { fixture } = await configure([workspace('daily', 'Daily portfolio')]);
    fixture.detectChanges();
    const main = fixture.nativeElement.querySelector('main') as HTMLElement;
    const list = main.querySelector('.document-grid')!;
    const actions = main.querySelector('.start-actions')!;
    expect(actions.compareDocumentPosition(list) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(actions.querySelectorAll('button')).toHaveLength(2);
    expect(list.querySelector('a')?.getAttribute('href')).toBe('/workspaces/daily/overview');
    expect(list.querySelector('details')?.open).toBe(false);
  });

  it('filters longer lists by name while keeping server order', async () => {
    const { fixture } = await configure(['Zebra savings', 'Cash', 'Alpha savings', 'Broker', 'Shares', 'Family']
      .map((name, index) => workspace(String(index), name)));
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    const search = root.querySelector('input[type=search]') as HTMLInputElement;
    search.value = 'SAVINGS';
    search.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(Array.from(root.querySelectorAll('.document-grid h2'), heading => heading.textContent)).toEqual(['Zebra savings', 'Alpha savings']);
    search.value = 'missing';
    search.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(root.textContent).toContain('No matching portfolios');
  });

  it('creates an empty database portfolio and opens it', async () => {
    const { fixture, api, router } = await configure();
    fixture.componentInstance.showAction('create');
    fixture.detectChanges();
    const form = fixture.nativeElement.querySelector('form.workspace-form') as HTMLFormElement;
    form.querySelectorAll('input')[0].value = ' Empty portfolio ';
    form.querySelectorAll('input')[1].value = 'eur';
    form.dispatchEvent(new Event('submit', { cancelable: true }));
    expect(api.createWorkspace).toHaveBeenCalledWith('Empty portfolio', 'EUR');
    expect(router.navigate).toHaveBeenCalledWith(['/workspaces', 'empty', 'overview']);
  });

  it('imports a file into PostgreSQL and clears the password', async () => {
    const { fixture, api } = await configure(); fixture.detectChanges();
    const file = new File(['portfolio'], 'source.xml');
    fixture.componentInstance.showAction('import');
    fixture.componentInstance.selectFile({ target: { files: { item: () => file } } } as unknown as Event);
    fixture.detectChanges();
    const password = fixture.nativeElement.querySelector('input[type=password]') as HTMLInputElement;
    password.value = 'secret';
    const form = fixture.nativeElement.querySelector('form.workspace-form') as HTMLFormElement;
    form.dispatchEvent(new Event('submit', { cancelable: true })); fixture.detectChanges();
    expect(api.importPortfolio).toHaveBeenCalled();
    expect(password.value).toBe('');
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Portfolio imported successfully');
  });

  it('shows a clear import validation error', async () => {
    const { fixture } = await configure([], new HttpErrorResponse({ status: 422, error: { message: 'Invalid PP file' } }));
    fixture.componentInstance.showAction('import');
    fixture.componentInstance.selectFile({ target: { files: { item: () => new File(['x'], 'bad.xml') } } as any } as Event);
    fixture.detectChanges();
    const form = fixture.nativeElement.querySelector('form.workspace-form') as HTMLFormElement;
    form.dispatchEvent(new Event('submit', { cancelable: true })); fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Invalid PP file');
  });

  it('shows the portfolio name and currency', async () => {
    const { fixture } = await configure([workspace('one', 'Retirement')]); fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('Retirement'); expect(text).toContain('EUR');
  });

  it('renders the server order and a date and time only when an opening has been recorded', async () => {
    const openedAt = '2026-11-13T14:45:00Z';
    const { fixture } = await configure([workspace('recent', 'Zebra', openedAt), workspace('older', 'Alpha')]);
    fixture.detectChanges();
    const cards = (fixture.nativeElement as HTMLElement).querySelectorAll('.document-grid article');
    expect(cards[0].querySelector('h2')?.textContent).toBe('Zebra');
    expect(cards[0].querySelector('time')?.dateTime).toBe(openedAt);
    expect(cards[0].querySelector('time')?.textContent).toBeTruthy();
    expect(cards[1].querySelector('time')).toBeNull();
  });

  it('deletes the named portfolio only after confirmation and reloads the list', async () => {
    const { fixture, api } = await configure([workspace('one', 'Retirement'), workspace('two', 'Savings')]);
    fixture.detectChanges();
    const confirm = vi.spyOn(globalThis, 'confirm').mockReturnValueOnce(false).mockReturnValueOnce(true);
    const actions = fixture.nativeElement.querySelector('.document-grid summary') as HTMLElement;
    actions.click();
    const button = fixture.nativeElement.querySelector('.document-grid button.danger') as HTMLButtonElement;
    try {
      button.click();
      expect(api.deleteWorkspace).not.toHaveBeenCalled();
      button.click();
      expect(confirm).toHaveBeenCalledWith('Permanently delete “Retirement” and all its data?');
      expect(api.deleteWorkspace).toHaveBeenCalledExactlyOnceWith('one');
      fixture.detectChanges();
      expect(fixture.nativeElement.querySelector('.document-grid').textContent).not.toContain('Retirement');
      expect(fixture.nativeElement.querySelector('.document-grid').textContent).toContain('Savings');
    } finally {
      confirm.mockRestore();
    }
  });
});

function workspace(id: string, name: string, lastOpenedAt: string | null = null): WorkspaceInfo {
  return { id, name, baseCurrency: 'EUR', dataVersion: 0, version: 0, lastOpenedAt };
}
