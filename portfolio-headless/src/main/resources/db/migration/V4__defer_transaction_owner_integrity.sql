ALTER TABLE transaction_legs DROP CONSTRAINT fk_transaction_legs_account;
ALTER TABLE transaction_legs ADD CONSTRAINT fk_transaction_legs_account
    FOREIGN KEY (account_id, workspace_id) REFERENCES accounts(id, workspace_id)
    DEFERRABLE INITIALLY DEFERRED;

ALTER TABLE transaction_legs DROP CONSTRAINT fk_transaction_legs_portfolio;
ALTER TABLE transaction_legs ADD CONSTRAINT fk_transaction_legs_portfolio
    FOREIGN KEY (investment_portfolio_id, workspace_id) REFERENCES investment_portfolios(id, workspace_id)
    DEFERRABLE INITIALLY DEFERRED;

ALTER TABLE transaction_legs DROP CONSTRAINT fk_transaction_legs_security;
ALTER TABLE transaction_legs ADD CONSTRAINT fk_transaction_legs_security
    FOREIGN KEY (security_id, workspace_id) REFERENCES securities(id, workspace_id)
    DEFERRABLE INITIALLY DEFERRED;
