// Writes a small workbook with exceljs (a real .xlsx writer) for XlsxReaderTest / ResearchImportTest.
const out = process.argv[2];
const ExcelJS = require(process.argv[3] + '/exceljs');
(async () => {
  const wb = new ExcelJS.Workbook();
  const sf = wb.addWorksheet('Salesforce companies');
  sf.addRow(['Rank', 'Company', 'Careers page', 'Est. CTC min (₹ LPA)', 'Est. CTC max (₹ LPA)', 'Mid (₹ LPA)', 'Category', 'Basis',
    'Key skills asked', 'Typical title', 'India hubs', 'My status', 'LinkedIn: Salesforce jobs in India', 'Careers link check (2026-12-21)', 'Notes / link']);
  sf.addRow([1, 'Atlassian', { text: 'Careers page', hyperlink: 'https://www.atlassian.com/company/careers' }, 24, 40, { formula: 'AVERAGE(D2:E2)', result: 32 },
    'Big tech / product (MNC)', 'Estimate from company tier', 'Apex, LWC, SOQL', 'Software Engineer – Salesforce', 'Bengaluru', 'Not checked',
    { text: 'Search LinkedIn', hyperlink: 'https://www.linkedin.com/jobs/search/?keywords=Salesforce%20developer%20Atlassian&location=India' },
    'Opened OK', 'Seen at https://jobs.example.com/123. Check the team']);
  sf.addRow([2, 'Salesforce', { text: 'Careers page', hyperlink: 'https://careers.salesforce.com/' }, 14.5, 22, { formula: 'AVERAGE(D3:E3)', result: 18.25 },
    'Salesforce (the company)', 'Salary data', { richText: [{ text: 'Apex', font: { bold: true } }, { text: ', LWC, Java' }] }, 'MTS', 'Hyderabad, Bengaluru', 'Applied',
    { text: 'Search LinkedIn', hyperlink: 'https://www.linkedin.com/jobs/search/?keywords=Salesforce%20developer%20Salesforce&location=India' },
    'Site blocks automated checks – opens in browser', '']);
  const rm = wb.addWorksheet('Read me (Salesforce)');
  ['Salesforce developer job market', 'Made 2026-12-21.', '', 'How to read the pay columns', '• "Est. CTC" is an ESTIMATE.'].forEach(l => rm.addRow([l]));
  await wb.xlsx.writeFile(out);
  console.log('wrote', out);
})();
