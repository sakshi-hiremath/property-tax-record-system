# Property Tax Record System (Java + MySQL + JDBC)

A clean, multi-page Property Tax Record System built with **Java 17**, **MySQL**, **JDBC**, and a zero-dependency responsive web UI.

## Features

1. **Dashboard (`index.html`)**: Live KPI summary (total parcels, assessed tax, collected revenue, pending/overdue dues) and instant parcel lookup.
2. **Property Registry & Document Dropbox (`properties.html`)**:
   - Add, edit, filter, and delete property records in MySQL.
   - **Drag-and-Drop Document Dropbox Vault**: Drag and drop property deeds, tax assessments, or ID proofs onto any parcel; files are stored in `uploads/` and indexed in MySQL (`property_documents`).
3. **Smart Tax Estimator & Eco-Rebate Simulator (`calculator.html`)**:
   - Simulate annual tax by property type and market value.
   - Toggle **Green & Citizen Rebates** (Solar Panels -10%, Rainwater Harvesting -5%, Senior Citizen -15%, Early Bird -5%) and save estimates directly to MySQL.
4. **Billing, Payments & Printable Receipts (`payments.html`)**:
   - Collect payments using a JDBC transaction (`setAutoCommit(false)`) that records the payment and marks the parcel `Paid`.
   - Generate and print official tax receipts.
5. **Ward Analytics & Audit Trail (`analytics.html`)**:
   - Visual collection breakdown by Ward/Zone and Property Type, plus a live MySQL audit log.

## Quick Start

1. **Start MySQL** (e.g., via XAMPP Control Panel or MySQL Server 8.4 service on port `3306`).
2. **Configure credentials** (if your MySQL `root` user has a password, update `db.password` in `config/db.properties`).
3. **Run the application**:
   Double-click `run.bat` or run in terminal:
   ```bat
   run.bat
   ```
   The server automatically creates `property_tax_db`, all required tables, and sample data on first startup (or you can run `sql/schema.sql` manually).
4. Open **http://localhost:8080** in your browser.
