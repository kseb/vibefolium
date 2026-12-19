package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.VirtualBenchmarkPortfolio.Basis.PERIOD_START;
import static name.abuchen.portfolio.headless.VirtualBenchmarkPortfolio.Basis.SINCE_INCEPTION;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PerformanceEndpointTest
{
    @Test
    void preservesDefaultHistoryAndExposesIndependentHistoryRequest() throws Exception
    {
        var database = mock(DatabaseWorkspaceService.class);
        var controller = new WorkspaceController(mock(WorkspaceService.class), database,
                        mock(PortfolioFileImportService.class), mock(PortfolioExportService.class));
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        var id = UUID.randomUUID();
        var from = LocalDate.of(2024, 1, 1);
        var to = LocalDate.of(2024, 12, 31);
        mvc.perform(get("/api/workspaces/" + id + "/performance").param("from", from.toString())
                        .param("to", to.toString())).andExpect(status().isOk());
        verify(database).performance(id, from, to, null, null, null, true, SINCE_INCEPTION);
        mvc.perform(get("/api/workspaces/" + id + "/performance").param("from", from.toString())
                        .param("to", to.toString()).param("includeHistory", "false").param("portfolioId", "broker"))
                        .andExpect(status().isOk());
        verify(database).performance(id, from, to, "broker", null, null, false, SINCE_INCEPTION);
        mvc.perform(get("/api/workspaces/" + id + "/performance").param("from", from.toString())
                        .param("to", to.toString()).param("benchmarkSymbol", "EUNL.DE"))
                        .andExpect(status().isOk());
        verify(database).performance(id, from, to, null, null, "EUNL.DE", true, SINCE_INCEPTION);
        mvc.perform(get("/api/workspaces/" + id + "/performance").param("from", from.toString())
                        .param("to", to.toString()).param("benchmarkSymbol", "EUNL.DE")
                        .param("benchmarkBasis", "PERIOD_START")).andExpect(status().isOk());
        verify(database).performance(id, from, to, null, null, "EUNL.DE", true, PERIOD_START);
        mvc.perform(get("/api/workspaces/" + id + "/benchmarks/search").param("q", "World Fund"))
                        .andExpect(status().isOk());
        verify(database).searchBenchmarks(id, "World Fund");
        mvc.perform(get("/api/workspaces/" + id + "/performance-history").param("to", to.toString())
                        .param("portfolioId", "broker")).andExpect(status().isOk());
        verify(database).performanceHistory(id, to, "broker");
    }
}
