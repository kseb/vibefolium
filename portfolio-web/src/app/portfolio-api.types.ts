export interface ApiStatus {
  running: boolean;
}

export interface AuthenticatedUser {
  id: string;
  email: string | null;
  displayName: string;
  accessGranted: boolean;
  canViewStatus: boolean;
}

export interface StatusCounts {
  portfolios: number;
  securities: number;
  transactions: number;
  estimatedBytes: number;
}

export interface InstanceStatus {
  inventory: {
    snapshotAt: string | null;
    state: 'WAITING' | 'CURRENT' | 'STALE' | 'FAILED';
    totals: {
      users: number;
      workspaces: number;
      portfolios: number;
      securities: number;
      transactions: number;
      databaseBytes: number;
      pendingDeletions: number;
    } | null;
    users: {
      id: string;
      displayName: string;
      email: string | null;
      lastLoginAt: string;
      missingSince: string | null;
      counts: StatusCounts | null;
      workspaces: { id: string; name: string; counts: StatusCounts | null }[];
    }[];
  };
  jobs: CleanupJobStatus[];
  quotes: {
    activity: {
      kind: QuoteKind;
      stored: number;
      succeeded: number;
      failed: number;
      lastAttemptAt: string | null;
      lastStoredAt: string | null;
    }[];
    lastScheduledRunAt: string | null;
    affectedSecurities: number;
    issueCount: number;
    issues: QuoteIssue[];
  };
}

type QuoteKind = 'LATEST' | 'HISTORICAL';

export interface QuoteIssue {
  workspace: string;
  security: string;
  ticker: string | null;
  kind: QuoteKind;
  source: 'SCHEDULED' | 'DEMAND' | 'MANUAL';
  problem: 'PROVIDER_ERROR' | 'NO_DATA' | 'INVALID_DATA' | 'AUTHENTICATION' | 'RATE_LIMITED';
  lastPriceDate: string | null;
  failedAt: string;
}

export interface CleanupJobStatus {
  job: 'CSV_SESSIONS' | 'CSV_BATCHES' | 'PDF_SESSIONS' | 'RECONCILIATION' | 'POCKET_ID_ACCOUNTS';
  state: 'WAITING' | 'RUNNING' | 'SUCCESS' | 'FAILED';
  lastStartedAt: string | null;
  lastFinishedAt: string | null;
  lastSuccessAt: string | null;
  durationMs: number | null;
  removed: number | null;
  errors: number | null;
}

export interface WorkspaceInfo {
  id: string;
  name: string;
  baseCurrency: string;
  dataVersion: number;
  version: number;
  lastOpenedAt: string | null;
}

export interface MigrationArea { area: string; status: 'SUPPORTED' | 'NOT_YET_MIGRATED'; sourceItemCount: number; }
export interface TaxonomyImportReport {
  taxonomies: number; classifications: number; assignments: number; auxiliaryPayloads: number;
}
export interface DatabaseImportReport {
  accounts: number; portfolios: number; securities: number; securityProperties: number;
  historicalPrices: number; latestPrices: number; transactions: TransactionImportReport;
  taxonomies: TaxonomyImportReport; areas: MigrationArea[];
}
export interface TransactionImportReport {
  economicEvents: number; transactionLegs: number; transactionUnits: number; buySellEvents: number;
  accountTransfers: number; portfolioTransfers: number; standaloneTransactions: number;
}
export interface PortfolioImportSummary {
  baseCurrency: string; accountCount: number; portfolioCount: number; securityCount: number; taxonomyCount: number;
}
export interface DatabaseImportResult {
  workspace: WorkspaceInfo; report: DatabaseImportReport; validation: PortfolioImportSummary;
}
export interface ClientInfo {
  baseCurrency: string; fileVersion: number; accountCount: number; portfolioCount: number; securityCount: number;
}

export interface ApiError {
  code: string;
  message: string;
  details: unknown | null;
  fieldErrors: Record<string, string[]>;
}

export type PortfolioDocumentState = 'AVAILABLE' | 'LOADED' | 'PASSWORD_REQUIRED' | 'LOAD_ERROR';

export interface PortfolioDocument {
  id: string;
  name: string;
  fileName: string;
  state: PortfolioDocumentState;
  loaded: boolean;
  passwordRequired: boolean;
  dirty: boolean;
  dirtySince: string | null;
  dirtyReason: string | null;
  lastLoadedAt: string | null;
  lastSavedAt: string | null;
  lastModifiedOnDisk: string;
  error: string | null;
}

export interface DocumentSaveResult {
  documentId: string;
  fileName: string;
  saved: boolean;
  backupCreated: boolean;
  backupFileName: string | null;
  savedAt: string | null;
  dirtyAfterSave: boolean;
  error: string | null;
}

export interface DocumentUploadSummary {
  baseCurrency: string;
  accountCount: number;
  portfolioCount: number;
  securityCount: number;
  taxonomyCount: number;
}

export interface DocumentUploadResult {
  document: PortfolioDocument;
  validation: DocumentUploadSummary;
}

export interface MoneyValue {
  amount: number;
  currency: string;
}

export interface CsvImportTarget {
  id: string;
  name: string;
  currency: string | null;
}

export interface CsvImportMode {
  code: string;
  label: string;
  fixedMapping: boolean;
}

export interface CsvTargetField {
  code: string;
  name: string;
  required: boolean;
  kind: 'TEXT' | 'DATE' | 'AMOUNT' | 'ENUM';
  formats: string[];
  defaultTypeMappings: CsvTypeMapping[];
}

export interface CsvTypeMapping {
  targetType: string;
  label: string;
  csvValue: string;
  group: string;
  description?: string;
}

export interface CsvExactTypeMapping {
  sourceValue: string;
  targetType: string;
}

export interface CsvSourceTypeValue {
  sourceValue: string;
  sourceRows: number[];
  selectedTargetType: string | null;
  resolvedTypeCounts: Record<string, number>;
}

export interface CsvSourceColumn {
  columnIndex: number;
  header: string;
  samples: string[];
  targetField: string | null;
  decimalSeparator: ',' | '.' | null;
  typeMappings: CsvTypeMapping[];
  exactTypeMappings?: CsvExactTypeMapping[];
  typeValues?: CsvSourceTypeValue[];
}

export interface CsvColumnMapping {
  columnIndex: number;
  targetField: string | null;
  decimalSeparator: ',' | '.' | null;
  typeMappings: CsvTypeMapping[];
  exactTypeMappings?: CsvExactTypeMapping[];
}

export type CsvAmountSemantics = 'AMOUNT_IS_FINAL' | 'AMOUNT_EXCLUDES_CHARGES';

export interface CsvMappingRequest {
  importType: string;
  delimiter: string;
  skipRows: number;
  skipTrailingRows: number;
  accountId: string | null;
  portfolioId: string | null;
  columns: CsvColumnMapping[];
  identifierSelections: CsvIdentifierSelection[];
  amountSemantics?: CsvAmountSemantics;
}

export interface CsvIdentifierSelection {
  sourceRow: number;
  candidateId: string;
}

export interface CsvSecurityIdentifierCandidate {
  candidateId: string;
  isin: string | null;
  wkn: string | null;
  columnIndex: number;
  sourceHeader: string;
  excerpt: string;
}

export interface CsvSecurityIdentifierFinding {
  sourceRow: number;
  status: 'AUTO_SELECTED' | 'SELECTED' | 'AMBIGUOUS';
  selectedCandidateId: string | null;
  candidates: CsvSecurityIdentifierCandidate[];
  executionCorrelationRequired: boolean;
}

export interface CsvImportItem {
  sourceRow: number;
  status: 'VALID' | 'WARNING' | 'DUPLICATE' | 'ERROR';
  transactionType: string;
  dateTime: string | null;
  securityName: string | null;
  securityId: string | null;
  securityAction: 'NONE' | 'REUSE' | 'CREATE';
  shares: number | null;
  amount: MoneyValue | null;
  fees: MoneyValue | null;
  taxes: MoneyValue | null;
  accountId: string | null;
  accountName: string | null;
  portfolioId: string | null;
  portfolioName: string | null;
  messages: string[];
}

export type CsvStructuralRole = 'BLANK' | 'STRUCTURAL_METADATA' | 'HEADER' | 'FOOTER' | 'DATA' | 'MALFORMED_DATA';
export type CsvTerminalState = 'IMPORTED' | 'DUPLICATE' | 'LINKED_AS_TRANSFER' | 'IGNORED_WITH_REASON' | 'UNRESOLVED';

export interface CsvFieldInference {
  columnIndex: number;
  sourceHeader: string;
  canonicalField: string;
  confidence: number;
  evidence: string[];
  competingFields: string[];
}

export interface CsvSourceRecord {
  sourceFileId: string;
  logicalRecordNumber: number;
  contentHash: string;
  structuralRole: CsvStructuralRole;
  terminalState: CsvTerminalState;
  eventId: string | null;
  diagnostics: string[];
}

export interface CsvCoverage {
  logicalRecords: number;
  structuralRecords: number;
  dataRecords: number;
  imported: number;
  duplicates: number;
  linkedAsTransfer: number;
  ignoredWithReason: number;
  unresolved: number;
}

export interface CsvAutomaticAnalysis {
  lineEnding: 'CRLF' | 'LF' | 'CR' | 'MIXED';
  quoteCharacter: string;
  headerRecord: number;
  encodingAmbiguous: boolean;
  encodingDiagnostics: string[];
  fieldInferences: CsvFieldInference[];
  records: CsvSourceRecord[];
  coverage: CsvCoverage;
}

export interface CsvAmountDetection {
  status: 'UNVERIFIED' | 'DETECTED' | 'FORMAT' | 'CONFLICT' | 'MIXED';
  detectedSemantics: CsvAmountSemantics | null;
  explicitSelection: boolean;
  evidence: { sourceRow: number; semantics: CsvAmountSemantics; csvAmount: MoneyValue;
    grossAmount: MoneyValue; fees: MoneyValue; taxes: MoneyValue; cashDebit: boolean }[];
}

export interface CsvImportPreview {
  importSessionId: string;
  documentId: string;
  fileName: string;
  createdAt: string;
  expiresAt: string;
  delimiter: string;
  skipRows: number;
  skipTrailingRows: number;
  sourceEncoding: string;
  importType: string;
  amountSemantics?: CsvAmountSemantics;
  amountDetection?: CsvAmountDetection | null;
  targetDetection?: { accountReason: string | null; portfolioReason: string | null } | null;
  mappingRequired: boolean;
  rowCount: number;
  validItemCount: number;
  warningCount: number;
  errorCount: number;
  duplicateCount: number;
  modes: CsvImportMode[];
  targetFields: CsvTargetField[];
  sourceColumns: CsvSourceColumn[];
  accounts: CsvImportTarget[];
  portfolios: CsvImportTarget[];
  accountId: string | null;
  portfolioId: string | null;
  items: CsvImportItem[];
  errors: string[];
  profileDetection?: CsvProfileDetection | null;
  openingBalances?: CsvOpeningBalance[];
  typeCounts?: Record<string, number>;
  automaticAnalysis?: CsvAutomaticAnalysis | null;
  identifierFindings: CsvSecurityIdentifierFinding[];
  transferCandidates: CsvTransferCandidate[];
}

export interface CsvOpeningBalance {
  accountId: string;
  accountName: string;
  effectiveDate: string;
  amount: MoneyValue;
  origin: 'MANUAL_OPENING_BALANCE';
}

export interface CsvImportResult {
  importSessionId: string;
  imported: number;
  skipped: number;
  duplicates: number;
  warnings: number;
  failed: number;
  createdSecurities: number;
  document: PortfolioDocument | null;
  workspace?: WorkspaceInfo;
  coverage?: CsvCoverage | null;
}

export interface CsvProfileColumn {
  sourceHeader: string;
  headerOccurrence: number;
  targetField: string;
  decimalSeparator: ',' | '.' | null;
  typeMappings: CsvTypeMapping[];
  exactTypeMappings?: CsvExactTypeMapping[];
}

export interface CsvImportProfile {
  id: string;
  documentId: string;
  name: string;
  importType: string;
  amountSemantics?: CsvAmountSemantics;
  skipRows: number;
  skipTrailingRows: number;
  delimiter: string;
  targetAccountId: string | null;
  targetAccountName: string | null;
  targetAccountCurrency: string | null;
  targetPortfolioId: string | null;
  targetPortfolioName: string | null;
  columns: CsvProfileColumn[];
  expectedHeaders?: string[];
  expectedColumnCount?: number;
  fileNamePattern?: string | null;
  status: 'ACTIVE' | 'MISSING_ACCOUNT' | 'MISSING_PORTFOLIO';
  createdAt: string;
  updatedAt: string;
}

export interface CsvProfileUpdateRequest {
  name: string;
  importType: string;
  amountSemantics?: CsvAmountSemantics;
  skipRows: number;
  skipTrailingRows: number;
  delimiter: string;
  targetAccountId: string | null;
  targetPortfolioId: string | null;
  columns: CsvProfileColumn[];
  fileNamePattern?: string | null;
}

export type CsvProfileDetectionStatus = 'AUTO_SELECTED' | 'SUGGESTED' | 'NO_MATCH' | 'AMBIGUOUS';

export interface CsvProfileCandidate {
  profileId: string;
  profileName: string;
  confidence: number;
  compatibility: 'INCOMPATIBLE' | 'POSSIBLE' | 'STRONG_MATCH';
  matched: string[];
  missing: string[];
  fileNameMatched: boolean;
}

export interface CsvProfileDetection {
  status: CsvProfileDetectionStatus;
  selectedProfileId: string | null;
  confidence: number | null;
  candidates: CsvProfileCandidate[];
}

export interface CsvBatchFile {
  importSessionId: string;
  fileName: string;
  accountId: string | null;
  accountName: string | null;
  accountCurrency: string | null;
  portfolioId: string | null;
  portfolioName: string | null;
  preview: CsvImportPreview;
  effectiveErrors: string[];
  correlationResolvedRows: number[];
}

export interface CsvNormalizedItem {
  id: string;
  importSessionId: string;
  fileName: string;
  sourceRow: number;
  accountId: string;
  accountName: string;
  dateTime: string;
  transactionType: string;
  shares: number | null;
  amount: MoneyValue;
  securityId: string | null;
  securityName: string | null;
  note: string | null;
  fees: MoneyValue | null;
  taxes: MoneyValue | null;
  transferEligible: boolean;
  status: string;
}

export type CsvTransferDecision = 'TRANSFER' | 'SEPARATE' | 'IGNORE';

export interface CsvTransferCandidate {
  id: string;
  withdrawalItemId: string;
  depositItemId: string;
  sourceAccountId: string;
  sourceAccountName: string;
  destinationAccountId: string;
  destinationAccountName: string;
  sourceDateTime: string;
  destinationDateTime: string;
  amount: MoneyValue;
  confidence: number;
  confidenceLevel: 'HIGH' | 'MEDIUM' | 'LOW' | 'AMBIGUOUS' | 'DUPLICATE';
  reasons: string[];
  sourceFileName: string;
  sourceRow: number;
  destinationFileName: string;
  destinationRow: number;
  decision: CsvTransferDecision;
  existingDuplicate: boolean;
}

export interface CsvSecurityCorrelation {
  eventId: string;
  executionSessionId: string;
  executionFileName: string;
  executionRow: number;
  cashSessionId: string;
  cashFileName: string;
  cashRow: number;
  securityIdentifier: string;
  shares: number;
  sharesSourceHeader: string;
  confidence: number;
  reasons: string[];
}

export interface CsvBatchPreview {
  batchId: string;
  documentId: string;
  createdAt: string;
  expiresAt: string;
  dateToleranceDays: number;
  analyzed: boolean;
  files: CsvBatchFile[];
  normalizedItems: CsvNormalizedItem[];
  transferCandidates: CsvTransferCandidate[];
  securityCorrelations?: CsvSecurityCorrelation[];
  accounts: CsvImportTarget[];
  portfolios: CsvImportTarget[];
  openingBalances?: CsvOpeningBalance[];
  errors: string[];
}

export interface CsvBatchResult {
  batchId: string;
  transfersImported: number;
  transactionsImported: number;
  skipped: number;
  duplicates: number;
  warnings: number;
  failed: number;
  createdSecurities: number;
  document: PortfolioDocument | null;
  workspace?: WorkspaceInfo;
  coverage?: CsvCoverage | null;
}

export interface AccountInfo {
  id: string;
  name: string;
  currency: string;
  currentBalance: number | null;
}

export interface PortfolioInfo {
  id: string;
  name: string;
  referenceAccountId: string | null;
  referenceAccountName: string | null;
}

export interface SecurityInfo {
  id: string;
  name: string;
  isin: string | null;
  wkn: string | null;
  tickerSymbol: string | null;
  currency: string;
}

export interface PriceValue {
  amount: number;
  currency: string;
}

export type QuoteUpdateResultStatus = 'UPDATED' | 'UNCHANGED' | 'SKIPPED' | 'FAILED';
export type QuoteUpdatePhaseStatus = 'UPDATED' | 'UNCHANGED' | 'UNAVAILABLE' | 'FAILED' | 'SKIPPED';
export type QuoteSkipReason =
  | 'NO_PROVIDER'
  | 'NO_TICKER'
  | 'MANUAL_SECURITY'
  | 'UNSUPPORTED_PROVIDER'
  | 'INACTIVE_SECURITY';

export interface SecurityQuoteStatus {
  securityId: string;
  securityName: string;
  providerId: string | null;
  providerName: string | null;
  configurationStatus:
    | 'CONFIGURED'
    | 'NO_PROVIDER'
    | 'NO_TICKER'
    | 'MANUAL_SECURITY'
    | 'UNSUPPORTED_PROVIDER'
    | 'INACTIVE_SECURITY';
  tickerSymbol: string | null;
  latestPrice: PriceValue | null;
  latestPriceDate: string | null;
}

export interface QuoteStatus {
  totalSecurities: number;
  configuredProviders: number;
  withoutConfiguredProvider: number;
  updateInProgress: boolean;
  securities: SecurityQuoteStatus[];
}

export interface QuoteUpdateResult {
  securityId: string;
  securityName: string;
  configuredProvider: string | null;
  effectiveProvider: string | null;
  fallbackUsed: boolean;
  fallbackSucceeded: boolean;
  status: QuoteUpdateResultStatus;
  skipReason: QuoteSkipReason | null;
  historical: QuoteUpdatePhase;
  latest: QuoteUpdatePhase;
  previousPrice: PriceValue | null;
  newPrice: PriceValue | null;
  priceDate: string | null;
  message: string | null;
}

export interface QuoteUpdatePhase {
  status: QuoteUpdatePhaseStatus;
  reason: string | null;
  technicalDetails: string | null;
}

export interface QuoteUpdateSummary {
  startedAt: string;
  finishedAt: string;
  totalSecurities: number;
  attempted: number;
  updated: number;
  unchanged: number;
  skipped: number;
  failed: number;
  fallbackSucceeded: number;
  fallbackFailed: number;
  results: QuoteUpdateResult[];
}

export interface OverviewAccount {
  id: string;
  name: string;
  currency: string;
  currentBalance: MoneyValue;
  valueInBaseCurrency: MoneyValue | null;
}

export interface OverviewPortfolio {
  id: string;
  name: string;
  currentValue: MoneyValue | null;
  referenceAccountId: string | null;
  referenceAccountName: string | null;
}

export interface Holding {
  securityId: string;
  name: string;
  isin: string | null;
  tickerSymbol: string | null;
  currency: string;
  totalShares: number;
  latestPrice: PriceValue | null;
  priceDate: string | null;
  currentMarketValue: MoneyValue;
  valueInBaseCurrency: MoneyValue | null;
}

export type SecurityTableRow = Holding | SecurityInfo;
export type SecurityTableSort = 'NAME' | 'TICKER' | 'ISIN' | 'CURRENCY';

export interface SecurityTableQuery {
  q: string;
  page: number;
  size: number;
  sort: SecurityTableSort;
  direction: 'ASC' | 'DESC';
}

export interface SecurityTablePage<T extends SecurityTableRow> {
  rows: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export type MarketDataFreshness =
  | 'FRESH'
  | 'STALE_REFRESHING'
  | 'STALE_PROVIDER_UNAVAILABLE'
  | 'MISSING';

export interface SecurityMarketDataStatus {
  securityId: string;
  securityName?: string | null;
  status: MarketDataFreshness;
  priceDate: string | null;
  observedAt: string | null;
  provider: string | null;
  message: string | null;
}

export interface MarketDataSummary {
  status: MarketDataFreshness;
  relevantSecurities: number;
  freshSecurities: number;
  refreshingSecurities: number;
  missingSecurities: number;
  securities: SecurityMarketDataStatus[];
}

export interface PortfolioOverview {
  dataVersion?: number | null;
  valuationDate: string;
  baseCurrency: string;
  totalCurrentValue: MoneyValue | null;
  totalCashValue: MoneyValue | null;
  totalSecuritiesValue: MoneyValue | null;
  accounts: OverviewAccount[];
  portfolios: OverviewPortfolio[];
  holdings: Holding[];
  marketData?: MarketDataSummary | null;
}

export interface PerformancePoint {
  date: string;
  value: MoneyValue;
  performance: number;
}

export interface AnnualReturn {
  year: number;
  referenceDate: string;
  from: string;
  to: string;
  partial: boolean;
  ytd: boolean;
  startValue: MoneyValue;
  endValue: MoneyValue;
  deposits: MoneyValue;
  withdrawals: MoneyValue;
  netCashFlow: MoneyValue;
  absolutePerformance: MoneyValue;
  ttwror: number;
  irr: number | null;
  warnings: string[];
}

export interface SinceInceptionPerformance {
  referenceDate: string;
  from: string;
  to: string;
  cumulativeTtwror: number;
  annualizedTtwror: number | null;
  annualizedIrr: number | null;
  annualizationAvailable: boolean;
}

export interface PortfolioPerformanceHistory {
  marketDataRefreshing?: boolean;
  to: string;
  availableFrom: string | null;
  annualReturns: AnnualReturn[];
  sinceInception: SinceInceptionPerformance | null;
  dataVersion: number;
}

export interface PortfolioPerformance {
  marketDataRefreshing?: boolean;
  dataVersion?: number | null;
  from: string;
  to: string;
  availableFrom: string | null;
  baseCurrency: string;
  startValue: MoneyValue | null;
  endValue: MoneyValue | null;
  absoluteChange: MoneyValue | null;
  ttwror: number | null;
  irr: number | null;
  hasData: boolean;
  timeSeries: PerformancePoint[];
  warnings: string[];
  annualReturns: AnnualReturn[];
  sinceInception: SinceInceptionPerformance | null;
  risk?: RiskAnalysis | null;
  benchmark?: BenchmarkAnalysis | null;
}

export type WealthProjectionReturnMode = 'MANUAL' | 'HISTORICAL_TTWROR';

export interface WealthProjectionScenarioRequest {
  id: string;
  returnMode: WealthProjectionReturnMode;
  annualReturn?: number | null;
}

export interface WealthProjectionRequest {
  monthlyContribution: number | null;
  horizonYears: number;
  targetDate?: string | null;
  annualInflation: number | null;
  primaryScenario: string;
  scenarios: WealthProjectionScenarioRequest[];
}

export interface WealthProjectionSettings {
  monthlyContribution: number | null;
  horizonYears: number;
  targetDate?: string | null;
  inflationEnabled: boolean;
  annualInflationPercent: number | null;
  primaryScenario: string;
  realChart: boolean;
  scenarios: Record<string, { selected: boolean; annualReturnPercent: number | null }>;
}

export interface WealthProjectionHistoricalPerformance {
  cumulativeTtwror: number;
  annualizedTtwror: number | null;
  annualizedIrr: number | null;
  historyStartDate: string;
  annualizationAvailable: boolean;
}

export interface WealthProjectionPoint {
  date: string;
  year: number | null;
  nominalPortfolioValue: MoneyValue;
  inflationAdjustedPortfolioValue: MoneyValue;
  currentPortfolioBase: MoneyValue;
  futureContributions: MoneyValue;
  investmentGrowth: MoneyValue;
}

export interface WealthProjectionMilestone {
  amount: MoneyValue;
  alreadyReached: boolean;
  crossingDate: string | null;
}

export interface WealthProjectionScenario {
  id: string;
  returnMode: WealthProjectionReturnMode;
  annualReturn: number | null;
  available: boolean;
  unavailableReason: string | null;
  points: WealthProjectionPoint[];
  milestones: WealthProjectionMilestone[];
}

export interface WealthProjectionResult {
  valuationDate: string;
  currentPortfolioValue: MoneyValue;
  workspaceCurrency: string;
  historicalPerformance: WealthProjectionHistoricalPerformance | null;
  monthlyContribution: MoneyValue;
  annualInflation: number | null;
  horizonYears: number;
  primaryScenario: string;
  scenarios: WealthProjectionScenario[];
  warnings: string[];
}

export interface SecurityHolding {
  portfolioId: string;
  portfolioName: string;
  shares: number;
  currentValue: MoneyValue;
  valueInBaseCurrency: MoneyValue | null;
}

export interface SecurityPerformanceSummary {
  from: string;
  to: string;
  costMethod: string;
  currentValue: MoneyValue;
  costBasis: MoneyValue;
  realizedGains: MoneyValue;
  unrealizedGains: MoneyValue;
  dividends: MoneyValue;
  fees: MoneyValue;
  taxes: MoneyValue;
  irr: number | null;
  ttwror: number | null;
}

export type SecurityPeriod = '1M' | '3M' | '6M' | 'YTD' | '1Y' | '3Y' | 'MAX';

export interface SecurityPricePoint {
  date: string;
  value: PriceValue;
}

export interface SecurityDetail {
  id: string;
  name: string;
  isin: string | null;
  wkn: string | null;
  tickerSymbol: string | null;
  currency: string;
  note: string | null;
  historicalFeed: string | null;
  latestFeed: string | null;
  calendar: string | null;
  retired: boolean;
  baseCurrency: string;
  latestPrice: PriceValue | null;
  latestPriceDate: string | null;
  totalShares: number;
  currentMarketValue: MoneyValue;
  valueInBaseCurrency: MoneyValue | null;
  holdings: SecurityHolding[];
  performance: SecurityPerformanceSummary | null;
  priceHistory: SecurityPricePoint[];
}

export interface SecurityTransaction {
  id: string;
  dateTime: string;
  type: string;
  securityId: string;
  securityName: string;
  portfolioId: string | null;
  portfolioName: string | null;
  relatedPortfolioId: string | null;
  relatedPortfolioName: string | null;
  accountId: string | null;
  accountName: string | null;
  shares: number | null;
  price: PriceValue | null;
  amount: MoneyValue;
  grossAmount: MoneyValue;
  fees: MoneyValue | null;
  taxes: MoneyValue | null;
  note: string | null;
}

export type TransactionType =
  | 'BUY'
  | 'SELL'
  | 'DIVIDEND'
  | 'DEPOSIT'
  | 'WITHDRAWAL'
  | 'INTEREST'
  | 'INTEREST_CHARGE'
  | 'FEES'
  | 'FEES_REFUND'
  | 'TAXES'
  | 'TAX_REFUND'
  | 'TRANSFER'
  | 'DELIVERY_INBOUND'
  | 'DELIVERY_OUTBOUND';

export interface TransactionOwnerInfo {
  id: string;
  name: string;
}

export interface TransactionEvent {
  id: string;
  dateTime: string;
  type: TransactionType;
  securityId: string | null;
  securityName: string | null;
  accountId: string | null;
  accountName: string | null;
  portfolioId: string | null;
  portfolioName: string | null;
  sourceAccount: TransactionOwnerInfo | null;
  destinationAccount: TransactionOwnerInfo | null;
  sourcePortfolio: TransactionOwnerInfo | null;
  destinationPortfolio: TransactionOwnerInfo | null;
  shares: number | null;
  price: PriceValue | null;
  amount: MoneyValue;
  grossAmount: MoneyValue | null;
  fees: MoneyValue | null;
  taxes: MoneyValue | null;
  sourceAmount: MoneyValue | null;
  destinationAmount: MoneyValue | null;
  currency: string;
  note: string | null;
  importedAt: string | null;
}

export interface TransactionPage {
  transactions: TransactionEvent[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  totals: TransactionTotals;
}

export interface TransactionDeletionResult {
  deleted: number;
  dataVersion: number;
}

export interface TransactionTotals {
  shares: number | null;
  amounts: MoneyValue[];
  fees: MoneyValue[];
  taxes: MoneyValue[];
}

export type TransactionSort = 'DATE' | 'IMPORTED' | 'TYPE' | 'DESCRIPTION' | 'SHARES' | 'AMOUNT';
export type TransactionSortDirection = 'ASC' | 'DESC';

export interface TransactionFilters {
  incomeOnly?: boolean;
  from?: string;
  to?: string;
  type?: TransactionType;
  securityId?: string;
  accountId?: string;
  portfolioId?: string;
  page?: number;
  size?: number;
  sort?: TransactionSort;
  direction?: TransactionSortDirection;
}

export interface TransactionSharesPreview {
  dataVersion: number;
  transactionId: string;
  securityName: string;
  transactionDate: string;
  transactionType: string;
  currentShares: number;
  proposedShares: number;
  portfolio: string | null;
  account: string | null;
  note: string | null;
  source: string | null;
  holdingBefore: number;
  holdingAfter: number;
  holdingBecomesZero: boolean;
}

export interface TransactionSharesCorrectionRequest {
  shares: number;
  reason?: string | null;
}

export interface TransactionSharesCorrectionResult {
  dataVersion: number;
  transactionId: string;
  auditId: string | null;
}

export interface TaxonomyInfo {
  id: string;
  name: string;
  rootClassificationId: string;
  rootClassificationName: string;
  classificationCount: number;
  hasAssignments: boolean;
  managed?: boolean;
  derived?: boolean;
}

export interface TaxonomyNode {
  id: string;
  name: string;
  parentId: string | null;
  /** Stored target weight relative to the parent’s distributable target. */
  configuredWeight: number | null;
  currentValue: MoneyValue;
  targetValue: MoneyValue | null;
  /** All three ratios use snapshot totalValue; null when totalValue is zero. */
  percentage: number | null;
  targetPercentage: number | null;
  deviationPercentage: number | null;
  /** Actual minus target: positive overweight, negative underweight. */
  deviationValue: MoneyValue | null;
  color: string | null;
  hasAssignments: boolean;
  children: TaxonomyNode[];
}

export interface TaxonomyDetail {
  /** Revision of the reconstructed DATABASE client; absent/null for file-backed reads. */
  dataVersion?: number | null;
  taxonomy: TaxonomyInfo;
  valuationDate: string;
  totalValue: MoneyValue;
  classifiedValue: MoneyValue;
  unassignedValue: MoneyValue;
  root: TaxonomyNode;
  warnings: string[];
}

export interface ClassificationContribution {
  investmentVehicleId: string;
  type: 'SECURITY' | 'ACCOUNT' | 'OTHER';
  name: string;
  assignedClassificationId: string;
  assignedClassificationName: string;
  nested: boolean;
  assignmentWeight: number;
  contributionValue: MoneyValue;
}

export interface ClassificationDetail {
  id: string;
  name: string;
  parentId: string | null;
  unassigned: boolean;
  currentValue: MoneyValue;
  percentage: number | null;
  targetPercentage: number | null;
  contributions: ClassificationContribution[];
}

export interface ClassificationWeight {
  classificationId: string | null;
  name: string;
  weight: number;
}

export interface SecurityTaxonomyClassification {
  taxonomyId: string;
  taxonomyKey: 'AUTO_ASSET_CLASS' | 'AUTO_COUNTRY' | 'AUTO_REGION' | 'AUTO_SECTOR';
  taxonomyName: string;
  mode: 'AUTO' | 'MANUAL';
  status: 'ELIGIBLE' | 'PROPOSED' | 'CURRENT' | 'STALE' | 'UNSUPPORTED' | 'AMBIGUOUS' | 'PARTIAL' | 'FAILED';
  assignments: ClassificationWeight[];
  proposal: ClassificationWeight[];
  provider: string | null;
  providerQuality?: string | null;
  exposureBasis?: string | null;
  providerVersion: string | null;
  normalizationVersion?: number | null;
  asOfDate: string | null;
  lastRefreshedAt: string | null;
  message: string | null;
}

export interface SecurityClassifications {
  securityId: string;
  securityName: string;
  taxonomies: SecurityTaxonomyClassification[];
  aiResearch?: ClassificationResearchDisclosure | null;
}

export interface ClassificationResearchDisclosure {
  recipient: string;
  identifiers: Record<string, string>;
}

export interface ClassificationResearchPreview {
  token: string | null;
  dimensions: Array<{
    taxonomyKey: SecurityTaxonomyClassification['taxonomyKey'];
    taxonomyName: string;
    assignments: ClassificationWeight[];
    unclassifiedWeight: number;
    asOfDate: string | null;
    sources: Array<{ url: string; title: string }>;
    previousAssignments?: ClassificationWeight[];
  }>;
}

export interface ManualClassificationRequest {
  mode: 'AUTO' | 'MANUAL';
  assignments: Array<{ classificationName: string; weight: number }>;
}

export interface ClassificationDimensionCoverage {
  taxonomyKey: SecurityTaxonomyClassification['taxonomyKey'];
  taxonomyName: string;
  classified: number;
  held: number;
}

export interface ClassificationCoverage {
  heldSecurities: number;
  dimensions: ClassificationDimensionCoverage[];
  statuses: Record<string, number>;
  providers: Record<string, number>;
}

export interface SecurityMetadata {
  name: string;
  isin: string | null;
  tickerSymbol: string | null;
  wkn: string | null;
}

export interface QuoteRefreshSettings {
  quoteRefreshPaused?: boolean;
  quotePauseReason?: string | null;
  quotePauseReviewOn?: string | null;
}

export interface SecurityMetadataResult extends SecurityMetadata, QuoteRefreshSettings {
  dataVersion: number;
}

export interface MergeSecurityOption {
  id: string;
  name: string;
  isin: string | null;
  tickerSymbol: string | null;
  currency: string;
}
export interface SecurityMergeRequest {
  otherSecurityId: string;
  ratio: number;
  pricePreference: 'CURRENT' | 'OTHER';
  classificationPreference: 'CURRENT' | 'OTHER';
}
export interface SecurityMergePreview {
  dataVersion: number;
  request: SecurityMergeRequest;
  current: MergeSecurityOption;
  other: MergeSecurityOption;
  movedTransactions: number;
  adjustedTransactions: number;
  currentPrices: number;
  otherPrices: number;
  overlappingPrices: number;
  overlappingTaxonomies: string[];
  conflictingProperties: number;
  currentShares: number;
  otherShares: number;
  mergedShares: number;
}
export interface SecurityMergeResult { dataVersion: number; securityId: string; auditId: string; }

export type CandidatePolicy = 'BROAD_ETFS' | 'ETFS' | 'ALL_SECURITIES';
export type RebalanceMode = 'FULL_REBALANCE' | 'INVEST_NEW_MONEY';
export type TaxonomyPriority = 'HIGH' | 'MEDIUM' | 'LOW';
export interface TaxonomySelection { taxonomy: 'REGION' | 'SECTOR' | 'ASSET_CLASS' | 'COUNTRY'; enabled: boolean; priority: TaxonomyPriority; }
export interface RebalancePreviewRequest { amount: MoneyValue; mode?: RebalanceMode; taxonomies?: TaxonomySelection[]; candidatePolicy?: CandidatePolicy; }
export interface TaxonomyImpact {
  taxonomy: TaxonomySelection['taxonomy']; taxonomyId: string | null; name: string;
  priority: TaxonomyPriority; normalizedWeight: number; relevantClassificationCount: number;
  errorBefore: number | null; errorAfter: number | null; improvement: number | null; relativeImprovement: number | null;
  impact: 'IMPROVED' | 'UNCHANGED' | 'WORSENED' | 'EXCLUDED' | 'UNAVAILABLE';
  exclusionReason: string | null; classifications: ClassificationProjection[];
}
export interface CombinedTargetImpact {
  objectiveBefore: number | null; objectiveAfter: number | null; improvement: number | null; relativeImprovement: number | null;
}
export interface RebalanceAdjustment {
  investmentVehicleId: string;
  type: 'SECURITY' | 'ACCOUNT';
  name: string;
  adjustment: MoneyValue;
  exact: boolean | null;
  ambiguous: boolean | null;
}
export interface RebalancePreview {
  mode: RebalanceMode;
  optimization: NewMoneySummary | null;
  taxonomyId: string;
  taxonomyName: string;
  valuationDate: string;
  requestedAmount: MoneyValue;
  currentTotalValue: MoneyValue;
  classifiedValue: MoneyValue;
  unassignedValue: MoneyValue;
  solverStatus: 'EXACT' | 'AMBIGUOUS' | 'INEXACT' | 'INEXACT_AMBIGUOUS' | 'NO_ADJUSTMENTS' | 'OPTIMIZED' | 'UNSUPPORTED';
  adjustments: RebalanceAdjustment[];
  totalPositiveAdjustments: MoneyValue;
  totalNegativeAdjustments: MoneyValue;
  netAdjustment: MoneyValue;
  /** Requested amount minus net; zero for successful new-money previews. */
  residual: MoneyValue;
  containsNegativeAdjustments: boolean;
  anyAmbiguous: boolean;
  anyInexact: boolean;
  /** Describes signs only, not feasibility or an optimized no-selling plan. */
  compatibility: 'BUY_ONLY_COMPATIBLE' | 'REQUIRES_REDUCTIONS';
  warnings: string[];
}

export interface TaxonomyTargetsRequest {
  targets: { classificationId: string; weight: number }[];
}

export interface CandidateUniverseSummary {
  policy: CandidatePolicy; evaluatedCount: number; eligibleCount: number;
  exclusionCounts: Record<string, number>;
  exclusions: { investmentVehicleId: string; name: string; instrumentType: string; reason: string }[];
}
export interface MissingEligibleInstrument {
  taxonomy: string; taxonomyId: string; classificationId: string; classification: string;
  targetWeight: number; currentWeight: number; reason: string;
}
export interface NewMoneySummary {
  candidateUniverse?: CandidateUniverseSummary | null;
  missingEligibleInstruments?: MissingEligibleInstrument[];
  status: 'OPTIMIZED' | 'NO_ELIGIBLE_VEHICLES' | 'INVALID_ALLOCATION' | 'NUMERICAL_FAILURE' | 'NO_IMPROVEMENT';
  objective: string;
  totalAllocated: MoneyValue;
  projectedPortfolioValue: MoneyValue;
  projectedUnassignedValue: MoneyValue;
  errorBefore: number | null;
  errorAfter: number | null;
  improvement: number | null;
  exactTargetReachable: boolean;
  purchaseCount: number;
  continuousOptimalityGap: number | null;
  classifications: ClassificationProjection[];
  taxonomies?: TaxonomyImpact[];
  combined?: CombinedTargetImpact | null;
}
export interface ClassificationProjection {
  id: string;
  name: string;
  parentId: string | null;
  actualBefore: MoneyValue;
  targetBefore: MoneyValue;
  actualAfter: MoneyValue;
  targetAfter: MoneyValue;
  percentageBefore: number | null;
  targetPercentageBefore: number | null;
  percentageAfter: number | null;
  targetPercentageAfter: number | null;
  deviationBefore: number | null;
  deviationAfter: number | null;
}

export interface RiskAnalysis {
  maxDrawdown: number | null; maxDrawdownFrom: string; maxDrawdownTo: string;
  maxDurationFrom: string; maxDurationTo: string;
  maxDurationDays: number; volatility: number | null;
  series: { date: string; drawdown: number | null }[];
}
export interface BenchmarkAnalysis {
  securityId: string; name: string; from: string | null; to: string | null; shortened: boolean;
  status: string; message: string; series: { date: string; portfolio: number | null; benchmark: number | null }[];
  virtualPortfolio?: VirtualBenchmarkPortfolio | null;
  marketData?: ExternalBenchmarkMarketData | null;
}

export type BenchmarkSelection = { source: 'workspace'; id: string } | { source: 'external'; symbol: string };
export type BenchmarkBasis = 'PERIOD_START' | 'SINCE_INCEPTION';

export interface ExternalBenchmarkListing {
  symbol: string;
  name: string;
  exchange: string | null;
  currency: string | null;
}

export interface ExternalBenchmarkMarketData extends Omit<ExternalBenchmarkListing, 'name'> {
  provider: string | null;
  status: 'REFRESHING' | 'READY' | 'NO_HISTORY' | 'UNAVAILABLE';
  firstQuoteDate: string | null;
}

export type VirtualBenchmarkStatus =
  'AVAILABLE' | 'NO_CASH_FLOWS' | 'MISSING_QUOTES' | 'MISSING_FX' | 'INSUFFICIENT_VALUE' | 'NEGATIVE_START_VALUE';

export interface VirtualBenchmarkPortfolio {
  status: VirtualBenchmarkStatus;
  issueDate: string | null;
  lastQuoteDate: string | null;
  actualEndValue: MoneyValue | null;
  virtualEndValue: MoneyValue | null;
  difference: MoneyValue | null;
  series: { date: string; actualValue: MoneyValue; virtualValue: MoneyValue }[];
}
