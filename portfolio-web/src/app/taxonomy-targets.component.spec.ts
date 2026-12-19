import { TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';
import { PortfolioApiService } from './portfolio-api.service';
import { TaxonomyDetail, TaxonomyNode } from './portfolio-api.types';
import { TaxonomyTargetsComponent } from './taxonomy-targets.component';

function node(id: string, configuredWeight: number, children: TaxonomyNode[] = []): TaxonomyNode {
  return { id, name: id, parentId: id === 'Root' ? null : 'Root', configuredWeight, children,
    currentValue: { currency: 'EUR', amount: 100 }, targetValue: { currency: 'EUR', amount: 50 },
    percentage: 0.5, targetPercentage: 0.25, deviationPercentage: 0.25,
    deviationValue: { currency: 'EUR', amount: 50 }, color: null, hasAssignments: false };
}
function detail(): TaxonomyDetail {
  return { dataVersion: 7, taxonomy: { id: 'taxonomy', name: 'Allocation', rootClassificationId: 'Root',
    rootClassificationName: 'Root', classificationCount: 5, hasAssignments: true },
    valuationDate: '2026-09-06', totalValue: { currency: 'EUR', amount: 200 },
    classifiedValue: { currency: 'EUR', amount: 200 }, unassignedValue: { currency: 'EUR', amount: 0 },
    root: node('Root', 1, [node('Equity', .8, [node('Europe', .3), node('US', .7)]), node('Cash', .2)]), warnings: [] };
}

describe('TaxonomyTargetsComponent', () => {
  async function setup() {
    const api = { updateTaxonomyTargets: vi.fn(() => of({ dataVersion: 8 })) };
    await TestBed.configureTestingModule({ imports: [TaxonomyTargetsComponent], providers: [{ provide: PortfolioApiService, useValue: api }] }).compileComponents();
    const fixture = TestBed.createComponent(TaxonomyTargetsComponent);
    fixture.componentRef.setInput('workspaceId', 'workspace');
    fixture.componentRef.setInput('detail', detail()); fixture.componentRef.setInput('locale', 'en-US');
    fixture.detectChanges();
    return { fixture, api };
  }

  it('opens a populated tree with explicit parent-relative targets and fixed root', async () => {
    const { fixture } = await setup();
    fixture.nativeElement.querySelector('button').click(); fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('input[aria-label="Target for Europe"]').value).toBe('30.00');
    expect(fixture.nativeElement.textContent).toContain('% of Equity');
    expect(fixture.nativeElement.textContent).toContain('Actual · total portfolio');
    expect(fixture.nativeElement.querySelector('input[aria-label="Target for Root"]')).toBeNull();
    expect(fixture.nativeElement.querySelectorAll('input')).toHaveLength(4);
  });

  it('saves top-level and nested weights together as exact PP integers', async () => {
    const { fixture, api } = await setup();
    fixture.componentInstance.begin(); fixture.detectChanges();
    const change = (name: string, value: string) => {
      const input = fixture.nativeElement.querySelector(`input[aria-label="Target for ${name}"]`);
      input.value = value; input.dispatchEvent(new Event('input'));
    };
    change('Equity', '75'); change('Cash', '25'); change('Europe', '25,25'); change('US', '74.75');
    const saved = vi.fn(); fixture.componentInstance.saved.subscribe(saved);
    fixture.componentInstance.save(); fixture.detectChanges();
    expect(api.updateTaxonomyTargets).toHaveBeenCalledWith('workspace', 'taxonomy', 7, { targets: [
      { classificationId: 'Equity', weight: 7500 }, { classificationId: 'Europe', weight: 2525 },
      { classificationId: 'US', weight: 7475 }, { classificationId: 'Cash', weight: 2500 },
    ] });
    expect(saved).toHaveBeenCalledOnce(); expect(fixture.componentInstance.editing()).toBe(false);
  });

  it('rejects negative, excessive, fractional precision and excessive sibling totals', async () => {
    const { fixture, api } = await setup();
    fixture.componentInstance.begin();
    for (const value of ['-1', '101', '2.555', 'abc', '']) {
      fixture.componentInstance.drafts.update(d => ({ ...d, Europe: value }));
      fixture.componentInstance.save();
      expect(fixture.componentInstance.validation()).toContain('0 to 100%');
    }
    fixture.componentInstance.drafts.update(d => ({ ...d, Europe: '60' }));
    fixture.componentInstance.save();
    expect(fixture.componentInstance.validation()).toContain('under Equity exceed 100%');
    expect(api.updateTaxonomyTargets).not.toHaveBeenCalled();
  });

  it('shows incomplete totals without normalizing and cancel discards edits', async () => {
    const { fixture, api } = await setup();
    fixture.componentInstance.begin();
    fixture.componentInstance.drafts.update(d => ({ ...d, Europe: '20' }));
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('child targets total 90%');
    expect(fixture.componentInstance.validation()).toBe('');
    fixture.componentInstance.cancel(); fixture.componentInstance.begin();
    expect(fixture.componentInstance.drafts()['Europe']).toBe('30.00');
    expect(api.updateTaxonomyTargets).not.toHaveBeenCalled();
  });

  it('preserves the draft on conflict and requires explicit reload', async () => {
    const { fixture, api } = await setup();
    api.updateTaxonomyTargets.mockReturnValue(throwError(() => ({ status: 409 })));
    fixture.componentInstance.begin();
    fixture.componentInstance.drafts.update(d => ({ ...d, Europe: '20' }));
    fixture.componentInstance.save(); fixture.detectChanges();
    expect(fixture.componentInstance.drafts()['Europe']).toBe('20');
    expect(fixture.nativeElement.textContent).toContain('The workspace changed');
    fixture.componentInstance.save(); expect(api.updateTaxonomyTargets).toHaveBeenCalledTimes(1);
    const reload = vi.fn(); fixture.componentInstance.reload.subscribe(reload);
    const button = Array.from(fixture.nativeElement.querySelectorAll('button') as NodeListOf<HTMLButtonElement>)
      .find(button => button.textContent?.includes('Reload targets'))!;
    button.click(); expect(reload).toHaveBeenCalledOnce();
  });

  it('displays a missing classification error without losing entered weights', async () => {
    const { fixture, api } = await setup();
    api.updateTaxonomyTargets.mockReturnValue(throwError(() => ({ status: 404, error: { message: 'Classification not found' } })));
    fixture.componentInstance.begin(); fixture.componentInstance.save(); fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Classification not found');
    expect(fixture.componentInstance.editing()).toBe(true);
  });
});
