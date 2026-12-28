CREATE DATABASE IF NOT EXISTS property_tax_db;
USE property_tax_db;

CREATE TABLE IF NOT EXISTS properties (
    id INT AUTO_INCREMENT PRIMARY KEY,
    parcel_id VARCHAR(32) NOT NULL UNIQUE,
    owner_name VARCHAR(120) NOT NULL,
    owner_contact VARCHAR(120),
    property_type ENUM('Residential', 'Commercial', 'Industrial', 'Agricultural') NOT NULL,
    ward_zone VARCHAR(60) NOT NULL,
    area_sqft DOUBLE NOT NULL,
    assessed_value DECIMAL(14,2) NOT NULL,
    tax_year INT NOT NULL,
    eco_rebate_pct DOUBLE DEFAULT 0,
    tax_amount DECIMAL(12,2) NOT NULL,
    status ENUM('Paid', 'Pending', 'Overdue') NOT NULL DEFAULT 'Pending',
    address VARCHAR(255),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS payments (
    id INT AUTO_INCREMENT PRIMARY KEY,
    receipt_no VARCHAR(40) NOT NULL UNIQUE,
    property_id INT NOT NULL,
    amount_paid DECIMAL(12,2) NOT NULL,
    payment_method VARCHAR(40) NOT NULL,
    paid_by VARCHAR(120) NOT NULL,
    payment_date TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    notes VARCHAR(255),
    FOREIGN KEY (property_id) REFERENCES properties(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS property_documents (
    id INT AUTO_INCREMENT PRIMARY KEY,
    property_id INT NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    stored_name VARCHAR(255) NOT NULL,
    doc_category VARCHAR(60) NOT NULL,
    file_size BIGINT NOT NULL,
    uploaded_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (property_id) REFERENCES properties(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id INT AUTO_INCREMENT PRIMARY KEY,
    action_type VARCHAR(40) NOT NULL,
    description VARCHAR(255) NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Seed sample records only if properties table is empty
INSERT INTO properties (parcel_id, owner_name, owner_contact, property_type, ward_zone, area_sqft, assessed_value, tax_year, eco_rebate_pct, tax_amount, status, address)
SELECT * FROM (
    SELECT 'TX-1001', 'Aarav Sharma', 'aarav.sharma@example.com', 'Residential', 'North Ward', 1850, 420000.00, 2026, 10.0, 3024.00, 'Paid', '14 Maple Residency, North Ward'
    UNION ALL
    SELECT 'TX-1002', 'Priya Patel', 'priya.patel@example.com', 'Commercial', 'Central Business District', 3400, 980000.00, 2026, 5.0, 13965.00, 'Pending', '88 Market Plaza, CBD'
    UNION ALL
    SELECT 'TX-1003', 'Vikram Mehta', 'vikram.m@example.com', 'Industrial', 'East Industrial Park', 6200, 1250000.00, 2026, 0.0, 22500.00, 'Overdue', 'Plot 7, East Industrial Park'
    UNION ALL
    SELECT 'TX-1004', 'Sneha Nair', 'sneha.nair@example.com', 'Residential', 'South Green Zone', 2100, 510000.00, 2026, 15.0, 3468.00, 'Paid', '22 Lakeview Terrace, South Zone'
    UNION ALL
    SELECT 'TX-1005', 'Rohan Verma', 'rohan.v@example.com', 'Agricultural', 'West Valley', 12000, 350000.00, 2026, 10.0, 1260.00, 'Pending', 'Survey 42, West Valley'
) AS tmp
WHERE NOT EXISTS (SELECT 1 FROM properties LIMIT 1);

INSERT INTO payments (receipt_no, property_id, amount_paid, payment_method, paid_by, notes)
SELECT 'RCPT-2026-0001', p.id, p.tax_amount, 'UPI / Online', p.owner_name, 'Annual 2026 tax settled with Solar Rebate'
FROM properties p
WHERE p.parcel_id = 'TX-1001'
  AND NOT EXISTS (SELECT 1 FROM payments WHERE receipt_no = 'RCPT-2026-0001');

INSERT INTO payments (receipt_no, property_id, amount_paid, payment_method, paid_by, notes)
SELECT 'RCPT-2026-0002', p.id, p.tax_amount, 'Card', p.owner_name, 'Annual 2026 tax settled with Green + Early Bird Rebate'
FROM properties p
WHERE p.parcel_id = 'TX-1004'
  AND NOT EXISTS (SELECT 1 FROM payments WHERE receipt_no = 'RCPT-2026-0002');

INSERT INTO audit_logs (action_type, description)
SELECT 'SYSTEM_INIT', 'Initialized Property Tax Record System with sample parcels'
WHERE NOT EXISTS (SELECT 1 FROM audit_logs LIMIT 1);
