import { AccountInfo, PortfolioInfo, MoneyValue, PortfolioOverview, SecurityMarketDataStatus } from './portfolio-api.types';
export interface QualityIssue {
  code: string; severity: string; message: string; entityName: string; securityId: string | null;
  taxonomyId: string | null; transactionId: string | null; observedAt: string;
}
export interface PausedQuoteRefresh {
  securityId: string; name: string; reason: string | null; reviewOn: string | null;
}
export interface QualityReport {
  dataVersion: number; observedAt: string; issueCount: number;
  marketData: { status: string; securities: SecurityMarketDataStatus[] };
  issues: QualityIssue[]; warnings: string[]; pausedQuoteRefreshes?: PausedQuoteRefresh[];
}
export interface IncomeTotals {
  dividends: MoneyValue | null; interest: MoneyValue | null; interestCharges: MoneyValue | null;
  total: MoneyValue | null; taxes: MoneyValue | null; fees: MoneyValue | null; complete: boolean; count: number;
}
export interface IncomeBucket { key: string; label: string; totals: IncomeTotals }
export interface IncomePayment {
  transactionId: string; accountId: string; accountName: string; securityId: string | null; securityName: string | null;
  date: string; type: string; originalNet: MoneyValue; originalGross: MoneyValue;
  net: MoneyValue | null; gross: MoneyValue | null; taxes: MoneyValue | null; fees: MoneyValue | null;
}
export interface IncomeReport {
  dataVersion: number; from: string; to: string; baseCurrency: string; gross: boolean; totals: IncomeTotals;
  months: IncomeBucket[]; years: IncomeBucket[]; vehicles: IncomeBucket[]; payments: IncomePayment[]; warnings: string[];
}
export interface TransactionDraft {
  type: string; dateTime: string; accountId: string; portfolioId: string; securityId: string;
  targetAccountId: string; targetPortfolioId: string; currency: string; amount: string;
  targetAmount: string; shares: string; fees: string; taxes: string;
  forexCurrency: string; forexGross: string; exchangeRate: string; note: string; exDate: string | null;
  units?: UnitDraft[] | null; targetUnits?: UnitDraft[] | null;
}
export interface UnitDraft { type: string; amount: string; currency: string; forexAmount: string; forexCurrency: string; exchangeRate: string }
export interface BookingPreview {
  dataVersion: number; transactionId: string | null; draft: TransactionDraft;
  before: PortfolioOverview; after: PortfolioOverview; warnings: string[];
  legs: { type: string; owner: string; currency: string; amount: MoneyValue; shares: number }[];
}
export interface PdfItem {
  id: string; fileId: string; fileName: string; bank: string; description: string;
  type: string; date: string | null; amount: MoneyValue | null; securityName: string | null;
  selected: boolean; blocking: boolean; duplicate: boolean; messages: string[];
}
export interface PdfFile { id: string; name: string; excluded: boolean; errors: string[] }
export interface PdfPreview {
  id: string; dataVersion: number; expiresAt: string; accountId: string; portfolioId: string;
  files: PdfFile[]; items: PdfItem[]; canConfirm: boolean;
  accounts?: AccountInfo[]; portfolios?: PortfolioInfo[]; targetAccountId?: string; targetPortfolioId?: string;
}
export interface PdfResult { imported: number; dataVersion: number }
