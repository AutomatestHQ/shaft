package com.shaft.test.unittests;

import com.shaft.tools.io.ExcelFileManager;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;

public class ExcelFileManagerCoverageUnitTest {
    private static final Path TEMP_DIRECTORY = Path.of("target", "temp", "excelFileManagerCoverage");
    private final ThreadLocal<Path> excelFilePath = new ThreadLocal<>();
    private final ThreadLocal<ExcelFileManager> excelFileManager = new ThreadLocal<>();

    @BeforeMethod(alwaysRun = true)
    public void beforeMethod() throws IOException {
        Files.createDirectories(TEMP_DIRECTORY);
        Path workbookPath = Files.createTempFile(TEMP_DIRECTORY, "coverage-", ".xlsx");
        excelFilePath.set(workbookPath);
        createWorkbook(workbookPath);
        excelFileManager.set(new ExcelFileManager(workbookPath.toAbsolutePath().toString()));
    }

    @AfterMethod(alwaysRun = true)
    public void afterMethod() throws IOException {
        Path workbookPath = excelFilePath.get();
        if (workbookPath != null) {
            Files.deleteIfExists(workbookPath);
        }
        excelFileManager.remove();
        excelFilePath.remove();
    }

    @Test
    public void getCellDataShouldParseNumericDateBooleanAndBlankValues() {
        Assert.assertEquals(excelFileManager.get().getCellData("numericRow", "testData1"), "42");
        Assert.assertEquals(excelFileManager.get().getCellData("dateRow", "testData1"), "15/01/24");
        Assert.assertEquals(excelFileManager.get().getCellData("booleanRow", "testData1"), "true");
        Assert.assertEquals(excelFileManager.get().getCellData("blankRow", "testData1"), "");
    }

    @Test
    public void getCellDataShouldKeepTheFractionalPartOfDecimalNumbers() {
        Assert.assertEquals(excelFileManager.get().getCellData("decimalRow", "testData1"), "10.05");
        Assert.assertEquals(excelFileManager.get().getCellData("decimalTenthRow", "testData1"), "3.5");
    }

    @Test
    public void getCellDataShouldNotUseScientificNotation() {
        Assert.assertEquals(excelFileManager.get().getCellData("phoneNumberRow", "testData1"), "201001234567");
        Assert.assertEquals(excelFileManager.get().getCellData("smallDecimalRow", "testData1"), "0.0005");
    }

    @Test
    public void getCellDataShouldReturnTheCalculatedValueOfFormulaCells() {
        Assert.assertEquals(excelFileManager.get().getCellData("textFormulaRow", "testData1"), "abcd");
        Assert.assertEquals(excelFileManager.get().getCellData("booleanFormulaRow", "testData1"), "true");
        Assert.assertEquals(excelFileManager.get().getCellData("numericFormulaRow", "testData1"), "42");
    }

    @Test
    public void getCellDataShouldReturnEmptyStringWhenTargetCellIsMissing() {
        Assert.assertEquals(excelFileManager.get().getCellData("missingCellRow", "testData1"), "");
    }

    @Test
    public void getLastColumnNumberShouldStopAtFirstNonStringHeader() {
        Assert.assertEquals(excelFileManager.get().getLastColumnNumber("Sheet1"), 2);
    }

    @Test
    public void getCellDataShouldThrowWhenRowNameDoesNotExist() {
        Assert.expectThrows(RuntimeException.class,
                () -> excelFileManager.get().getCellData("missingRow", "testData1"));
    }

    @Test
    public void getCellDataShouldThrowWhenColumnNameDoesNotExist() {
        Assert.expectThrows(RuntimeException.class,
                () -> excelFileManager.get().getCellData("numericRow", "missingColumn"));
    }

    @Test
    public void getColumnNameUsingRowNameAndCellDataShouldThrowWhenCellDataDoesNotExist() {
        Assert.expectThrows(RuntimeException.class,
                () -> excelFileManager.get().getColumnNameUsingRowNameAndCellData("Sheet1", "numericRow", "missingValue"));
    }

    @Test
    public void getColumnNameUsingRowNameAndCellDataShouldSearchTheGivenSheet() {
        Assert.assertEquals(excelFileManager.get().getColumnNameUsingRowNameAndCellData("Sheet2", "numericRow", "42"), "Data2");
    }

    @Test
    public void getCellDataShouldFindRowsAndColumnsPastNumericOrMissingNames() {
        ExcelFileManager excel = excelFileManager.get();
        Assert.assertEquals(excel.getCellData("Sheet1", "1001", "testData1"), "numeric row name");
        Assert.assertEquals(excel.getCellData("Sheet1", "lastRow", "testData1"), "last row");
        Assert.assertEquals(excel.getCellData("Sheet1", "lastRow", "99"), "numeric column name");
        Assert.assertEquals(excel.getCellData("Sheet1", "lastRow", "testData5"), "last column");
    }

    private static void createWorkbook(Path path) throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook();
             OutputStream outputStream = Files.newOutputStream(path)) {
            XSSFSheet sheet = workbook.createSheet("Sheet1");
            XSSFSheet secondSheet = workbook.createSheet("Sheet2");
            Row secondHeader = secondSheet.createRow(0);
            secondHeader.createCell(0).setCellValue("key");
            secondHeader.createCell(1).setCellValue("Data1");
            secondHeader.createCell(2).setCellValue("Data2");
            Row secondRow = secondSheet.createRow(1);
            secondRow.createCell(0).setCellValue("numericRow");
            secondRow.createCell(1).setCellValue(7);
            secondRow.createCell(2).setCellValue(42);

            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("key");
            header.createCell(1).setCellValue("testData1");
            header.createCell(2).setCellValue("testData2");
            header.createCell(3).setCellValue(99);
            header.createCell(5).setCellValue("testData5");

            Row numericRow = sheet.createRow(1);
            numericRow.createCell(0).setCellValue("numericRow");
            numericRow.createCell(1).setCellValue(42);

            Row dateRow = sheet.createRow(2);
            dateRow.createCell(0).setCellValue("dateRow");
            var dateCell = dateRow.createCell(1);
            LocalDate localDate = LocalDate.of(2024, 1, 15);
            dateCell.setCellValue(java.util.Date.from(localDate.atStartOfDay(ZoneId.systemDefault()).toInstant()));
            CreationHelper creationHelper = workbook.getCreationHelper();
            CellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(creationHelper.createDataFormat().getFormat("dd/MM/yy"));
            dateCell.setCellStyle(dateStyle);

            Row booleanRow = sheet.createRow(3);
            booleanRow.createCell(0).setCellValue("booleanRow");
            booleanRow.createCell(1).setCellValue(true);

            Row blankRow = sheet.createRow(4);
            blankRow.createCell(0).setCellValue("blankRow");
            blankRow.createCell(1);

            Row missingCellRow = sheet.createRow(5);
            missingCellRow.createCell(0).setCellValue("missingCellRow");

            Row decimalRow = sheet.createRow(6);
            decimalRow.createCell(0).setCellValue("decimalRow");
            decimalRow.createCell(1).setCellValue(10.05);

            Row decimalTenthRow = sheet.createRow(7);
            decimalTenthRow.createCell(0).setCellValue("decimalTenthRow");
            decimalTenthRow.createCell(1).setCellValue(3.5);

            Row textFormulaRow = sheet.createRow(8);
            textFormulaRow.createCell(0).setCellValue("textFormulaRow");
            textFormulaRow.createCell(1).setCellFormula("CONCATENATE(\"ab\",\"cd\")");

            Row booleanFormulaRow = sheet.createRow(9);
            booleanFormulaRow.createCell(0).setCellValue("booleanFormulaRow");
            booleanFormulaRow.createCell(1).setCellFormula("1=1");

            Row numericFormulaRow = sheet.createRow(10);
            numericFormulaRow.createCell(0).setCellValue("numericFormulaRow");
            numericFormulaRow.createCell(1).setCellFormula("40+2");

            Row phoneNumberRow = sheet.createRow(11);
            phoneNumberRow.createCell(0).setCellValue("phoneNumberRow");
            phoneNumberRow.createCell(1).setCellValue(201001234567d);

            Row smallDecimalRow = sheet.createRow(12);
            smallDecimalRow.createCell(0).setCellValue("smallDecimalRow");
            smallDecimalRow.createCell(1).setCellValue(0.0005);

            Row numericNameRow = sheet.createRow(13);
            numericNameRow.createCell(0).setCellValue(1001);
            numericNameRow.createCell(1).setCellValue("numeric row name");

            Row missingNameRow = sheet.createRow(14);
            missingNameRow.createCell(1).setCellValue("no row name");

            Row lastRow = sheet.createRow(15);
            lastRow.createCell(0).setCellValue("lastRow");
            lastRow.createCell(1).setCellValue("last row");
            lastRow.createCell(3).setCellValue("numeric column name");
            lastRow.createCell(5).setCellValue("last column");
            creationHelper.createFormulaEvaluator().evaluateAll();

            workbook.write(outputStream);
        }
    }
}
