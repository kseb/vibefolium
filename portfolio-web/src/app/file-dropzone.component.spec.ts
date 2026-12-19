import { TestBed } from '@angular/core/testing';
import { FileDropzoneComponent } from './file-dropzone.component';

describe('FileDropzoneComponent', () => {
  it('appends every dropped file, renders names, and allows removing individual files', () => {
    const fixture = TestBed.createComponent(FileDropzoneComponent);
    fixture.componentRef.setInput('label', 'CSV files');
    const existing = new File(['x'], 'existing.csv');
    fixture.componentRef.setInput('files', [existing]);
    fixture.componentInstance.filesChange.subscribe(files => fixture.componentRef.setInput('files', files));
    fixture.detectChanges();
    const files = [new File(['a'], 'one.csv'), new File(['b'], 'two.csv')];
    const event = new Event('drop', { bubbles: true, cancelable: true });
    Object.defineProperty(event, 'dataTransfer', { value: { files } });
    fixture.nativeElement.querySelector('.dropzone').dispatchEvent(event);
    fixture.detectChanges();
    expect(event.defaultPrevented).toBe(true);
    expect(fixture.componentInstance.files()).toEqual([existing, ...files]);
    expect(fixture.nativeElement.querySelectorAll('li').length).toBe(3);
    fixture.nativeElement.querySelector('li button').click();
    fixture.detectChanges();
    expect(fixture.componentInstance.files()).toEqual(files);
    expect(fixture.nativeElement.querySelector('input').multiple).toBe(true);
  });

  it('supports multiple files from the picker and ignores drops while disabled', () => {
    const fixture = TestBed.createComponent(FileDropzoneComponent);
    fixture.componentRef.setInput('label', 'PDF files');
    const selected = vi.fn();
    fixture.componentInstance.filesChange.subscribe(selected);
    fixture.detectChanges();
    const files = [new File(['a'], 'one.pdf'), new File(['b'], 'two.pdf')];
    const input = fixture.nativeElement.querySelector('input');
    Object.defineProperty(input, 'files', { value: files });
    input.dispatchEvent(new Event('change'));
    expect(selected).toHaveBeenCalledWith(files);
    selected.mockClear();
    fixture.componentRef.setInput('disabled', true);
    fixture.detectChanges();
    const event = new Event('drop', { bubbles: true, cancelable: true });
    Object.defineProperty(event, 'dataTransfer', { value: { files } });
    fixture.nativeElement.querySelector('.dropzone').dispatchEvent(event);
    expect(selected).not.toHaveBeenCalled();
    expect(event.defaultPrevented).toBe(true);
  });
});
