import { ChartSyncService } from './chart-sync.service';
import { ChartHandle } from './performance-chart.renderer';

describe('ChartSyncService', () => {
  it('synchronizes only other charts in the same group and unregisters them', () => {
    const service = new ChartSyncService();
    const source = chartHandle();
    const peer = chartHandle();
    const otherGroup = chartHandle();
    service.register('performance', source);
    const unregisterPeer = service.register('performance', peer);
    service.register('projection', otherGroup);

    service.activate('performance', '2026-09-11', source);
    expect(peer.activateX).toHaveBeenCalledWith('2026-09-11');
    expect(source.activateX).not.toHaveBeenCalled();
    expect(otherGroup.activateX).not.toHaveBeenCalled();

    service.clear('performance', source);
    expect(peer.clearActive).toHaveBeenCalledOnce();

    unregisterPeer();
    service.activate('performance', '2026-09-12', source);
    expect(peer.activateX).toHaveBeenCalledOnce();
  });
});

function chartHandle(): ChartHandle {
  return {
    destroy: vi.fn(),
    activateX: vi.fn(),
    clearActive: vi.fn(),
  };
}
