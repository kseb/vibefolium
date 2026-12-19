import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { FormsModule } from '@angular/forms';
import { PreviewPageComponent } from './preview-page.component';

@Component({
  imports: [PreviewPageComponent, FormsModule],
  template: `<app-preview-page [items]="rows()" label="Rows" #pager>
    @for (row of pager.visible(); track row.id) { <label>{{ row.id }}<input type="checkbox" [(ngModel)]="row.selected"></label> }
  </app-preview-page>`,
})
class PreviewFixture {
  rows = signal(Array.from({ length: 2000 }, (_, id) => ({ id, selected: false })));
}

describe('preview pagination', () => {
  it('bounds rendered rows while keeping selections on other pages and during refreshes', async () => {
    const f = TestBed.createComponent(PreviewFixture); f.detectChanges(); await f.whenStable();
    expect(f.nativeElement.querySelectorAll('input')).toHaveLength(50);
    (f.nativeElement.querySelector('input') as HTMLInputElement).click();
    f.nativeElement.querySelectorAll('button')[1].click(); f.detectChanges(); await f.whenStable();
    (f.nativeElement.querySelector('input') as HTMLInputElement).click();
    expect(f.componentInstance.rows()[0].selected).toBe(true); expect(f.componentInstance.rows()[50].selected).toBe(true);
    f.componentInstance.rows.set([...f.componentInstance.rows()]); f.detectChanges(); await f.whenStable();
    expect(f.nativeElement.querySelector('label').textContent).toBe('50');
    f.nativeElement.querySelectorAll('button')[0].click(); f.detectChanges(); await f.whenStable();
    expect((f.nativeElement.querySelector('input') as HTMLInputElement).checked).toBe(true);
    expect(f.componentInstance.rows()).toHaveLength(2000);
  });

  it('clamps the current page after a shorter server preview arrives', async () => {
    const f = TestBed.createComponent(PreviewFixture); f.detectChanges(); await f.whenStable();
    f.nativeElement.querySelectorAll('button')[1].click(); f.detectChanges();
    f.componentInstance.rows.set(f.componentInstance.rows().slice(0, 10)); f.detectChanges(); await f.whenStable();
    expect(f.nativeElement.querySelectorAll('input')).toHaveLength(10);
    expect(f.nativeElement.querySelector('label').textContent).toBe('0');
    expect(f.nativeElement.querySelector('nav')).toBeNull();
  });
});
