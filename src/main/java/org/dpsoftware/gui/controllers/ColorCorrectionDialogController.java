/*
  ColorCorrectionDialogController.java

  Firefly Luciferin, very fast Java Screen Capture software designed
  for Glow Worm Luciferin firmware.

  Copyright © 2020 - 2026  Davide Perini  (https://github.com/sblantipodi)

  This program is free software: you can redistribute it and/or modify
  it under the terms of the GNU General Public License as published by
  the Free Software Foundation, either version 3 of the License, or
  (at your option) any later version.

  This program is distributed in the hope that it will be useful,
  but WITHOUT ANY WARRANTY; without even the implied warranty of
  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
  GNU General Public License for more details.

  You should have received a copy of the GNU General Public License
  along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/
package org.dpsoftware.gui.controllers;

import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.*;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.input.InputEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.RowConstraints;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.dpsoftware.FireflyLuciferin;
import org.dpsoftware.LEDCoordinate;
import org.dpsoftware.MainSingleton;
import org.dpsoftware.NativeExecutor;
import org.dpsoftware.config.*;
import org.dpsoftware.grabber.GrabberSingleton;
import org.dpsoftware.gui.GuiManager;
import org.dpsoftware.gui.GuiSingleton;
import org.dpsoftware.gui.LabelKey;
import org.dpsoftware.gui.TestCanvas;
import org.dpsoftware.gui.controllers.options.ColorCorrectionOptions;
import org.dpsoftware.gui.controllers.options.MiscTabOptions;
import org.dpsoftware.managers.PipelineManager;
import org.dpsoftware.managers.dto.HSLColor;
import org.dpsoftware.utilities.CommonUtility;

import java.awt.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Color correction dialog controller
 */
public class ColorCorrectionDialogController {

    @FXML
    public Slider redSaturation, redLightness, redHue;
    @FXML
    public Slider yellowSaturation, yellowLightness, yellowHue;
    @FXML
    public Slider greenSaturation, greenLightness, greenHue;
    @FXML
    public Slider cyanSaturation, cyanLightness, cyanHue;
    @FXML
    public Slider blueSaturation, blueLightness, blueHue;
    @FXML
    public Slider magentaSaturation, magentaLightness, magentaHue;
    @FXML
    public Slider saturation, saturationLightness;
    @FXML
    public Slider hueMonitorSlider;
    @FXML
    private Label hueMonitorValue;
    private boolean settingPreviewSample;
    @FXML
    public Slider greyChannel;
    @FXML
    public Slider whiteTemp;
    @FXML
    private Slider whiteBalanceRed, whiteBalanceGreen, whiteBalanceBlue;
    @FXML
    private Label whiteBalanceRedValue, whiteBalanceGreenValue, whiteBalanceBlueValue;
    @FXML
    private StackPane whiteBalanceSliders;
    @FXML
    private CheckBox whiteBalanceHighlightsOnly;
    @FXML
    private RowConstraints whiteBalanceRow;
    private boolean updatingWhiteBalanceControls;
    @FXML
    public Label redLabel;
    @FXML
    public Label yellowLabel;
    @FXML
    public Label greenLabel;
    @FXML
    public Label cyanLabel;
    @FXML
    public Label blueLabel;
    @FXML
    public Label magentaLabel;
    @FXML
    public Label masterLabel;
    @FXML
    public Label whiteGreyLabel;
    @FXML
    public ComboBox<String> halfFullSaturation;
    @FXML
    public ToggleButton latencyTestToggle;
    @FXML
    public ComboBox<String> latencyTestSpeed;
    @FXML
    public Button settingsBtn;
    @FXML
    public Button overlayBtn;
    @FXML
    public Button liveCaptureBtn;
    @FXML
    public Button tooltipBtn;
    TestCanvas testCanvas;
    boolean useHalfSaturation = false;
    int latencyTestMilliseconds = 1000;
    AnimationTimer animationTimer;
    // Inject main controller
    @FXML
    private SettingsController settingsController;

    /**
     * Initializes the default HSL correction used by the desktop dialog.
     *
     * @return mutable map containing the initial adjustment for each channel
     */
    public static Map<Enums.ColorEnum, HSLColor> initHSLMap() {
        return ColorCorrectionOptions.neutralHueMap();
    }

    /**
     * Inject main controller containing the TabPane
     *
     * @param settingsController TabPane controller
     */
    public void injectSettingsController(SettingsController settingsController) {
        this.settingsController = settingsController;
    }

    /**
     * Inject main test canvas
     *
     * @param testCanvas testCanvas instance
     */
    public void injectTestCanvas(TestCanvas testCanvas) {
        this.testCanvas = testCanvas;
    }

    /**
     * Initializes the calibration controls, keyboard navigation, and latency test.
     * The sample slider drives both the numeric readout and the temperature or grayscale shortcut.
     */
    @FXML
    protected void initialize() {
        configureSliderRange(ColorCorrectionOptions.HUE, redHue, yellowHue, greenHue, cyanHue, blueHue, magentaHue);
        configureSliderRange(ColorCorrectionOptions.SAMPLE_SLIDER, hueMonitorSlider);
        hueMonitorSlider.setBlockIncrement(ColorCorrectionOptions.SAMPLE_SLIDER.step());
        hueMonitorSlider.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.isShiftDown() || event.isControlDown() || event.isAltDown() || event.isMetaDown()) {
                return;
            }
            switch (event.getCode()) {
                case UP, KP_UP -> hueMonitorSlider.decrement();
                case DOWN, KP_DOWN -> hueMonitorSlider.increment();
                default -> {
                    return;
                }
            }
            event.consume();
        });
        var samplePosition = hueMonitorSlider.valueProperty().map(value -> (int) Math.round(value.doubleValue()));
        var sampleChannel = samplePosition.map(ColorCorrectionOptions::sampleChannel);
        hueMonitorValue.textProperty().bind(samplePosition.map(ColorCorrectionOptions::sampleLabel));
        whiteGreyLabel.textProperty().bind(sampleChannel.map(channel -> CommonUtility.getWord(
                Color.GRAY.equals(channel) ? LabelKey.GREY_LABEL_CORRECTION : LabelKey.WHITE_LABEL_CORRECTION)));
        configureSliderRange(ColorCorrectionOptions.SATURATION, redSaturation, yellowSaturation, greenSaturation,
                cyanSaturation, blueSaturation, magentaSaturation, saturation);
        configureSliderRange(ColorCorrectionOptions.LIGHTNESS, redLightness, yellowLightness, greenLightness,
                cyanLightness, blueLightness, magentaLightness, saturationLightness, greyChannel);
        Platform.runLater(() -> {
            if (NativeExecutor.isLinux()) {
                overlayBtn.setText(Constants.SHARP);
            }
            initListeners(redSaturation, yellowSaturation, greenSaturation, cyanSaturation, blueSaturation, magentaSaturation, saturation);
            initListeners(redLightness, yellowLightness, greenLightness, cyanLightness, blueLightness, magentaLightness, saturationLightness);
            initListeners(redHue, yellowHue, greenHue, cyanHue, blueHue, magentaHue, null);
            samplePosition.addListener((_, _, position) -> updateSamplePreview(position, sampleChannel.getValue()));
            hueMonitorSlider.setOnMouseReleased(_ -> updateSamplePreview(samplePosition.getValue(), sampleChannel.getValue()));
            whiteTemp.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
                if ((event.getCode() == KeyCode.RIGHT || event.getCode() == KeyCode.LEFT) && whiteTemp.isFocused()) {
                    setWhiteTemperature();
                }
            });
            whiteTemp.setOnMouseReleased(_ -> setWhiteTemperature());
            whiteGreyLabel.setOnMouseReleased(_ -> setWhiteGreyValue(sampleChannel.getValue()));
            whiteTemp.setValue(MainSingleton.getInstance().config.getWhiteTemperature() * 100);
            initWhiteBalanceControls();
            applyLabelClass(masterLabel, Constants.CSS_CLASS_LABEL);
            GuiSingleton.getInstance().selectedChannel = Color.BLACK;
            setPreviewSample(ColorCorrectionOptions.SAMPLE_SLIDER.neutral());
            String saturationLabel = CommonUtility.getWord(LabelKey.TC_FULL_SATURATION);
            for (String preset : ColorCorrectionOptions.SAMPLE_SATURATIONS) {
                halfFullSaturation.getItems().add(preset.equals(Constants.RGB) ? preset : saturationLabel + " (" + preset + ")");
            }
            halfFullSaturation.getSelectionModel().selectFirst();
            halfFullSaturation.valueProperty().addListener((_, _, _) ->
                    testCanvas.drawTestShapes(MainSingleton.getInstance().config, halfFullSaturation.getSelectionModel().getSelectedIndex()));
            for (int i = 1; i <= 10; i++) {
                latencyTestSpeed.getItems().add(i + "x");
            }
            latencyTestSpeed.setValue("1x");
            latencyTestSpeed.valueProperty().addListener((_, _, newVal) -> {
                stopLatencyTest();
                latencyTestMilliseconds = 1000 / Integer.parseInt(CommonUtility.removeChars(newVal));
                latencyTest();
            });
        });
    }

    /**
     * Configures the bounds and tick interval for the specified calibration sliders.
     *
     * @param range limits and increment of the calibration control
     * @param sliders desktop controls that use the shared range
     */
    private void configureSliderRange(ColorCorrectionOptions.Range range, Slider... sliders) {
        for (Slider slider : sliders) {
            slider.setMin(range.min());
            slider.setMax(range.max());
            slider.setMajorTickUnit(range.step());
        }
    }

    /**
     * Draws the selected hue or gray level and highlights its calibration row.
     *
     * @param position  rounded position of the test slider
     * @param reference calibration channel corresponding to the position
     */
    private void updateSamplePreview(int position, Color reference) {
        if (settingPreviewSample) {
            return;
        }
        GuiSingleton gui = GuiSingleton.getInstance();
        if (gui.testImageSliderValue == position && reference.equals(gui.selectedChannel)) {
            return;
        }
        gui.testImageSliderValue = position;
        showPreview(reference);
    }

    /**
     * Positions the test slider for a programmatically selected reference without redrawing the canvas.
     *
     * @param position hue or grayscale position on the test slider
     */
    private void setPreviewSample(double position) {
        GuiSingleton.getInstance().testImageSliderValue = (int) position;
        settingPreviewSample = true;
        hueMonitorSlider.setValue(position);
        settingPreviewSample = false;
    }

    /**
     * Selects a new row's reference while preserving the current sample when editing the same row.
     *
     * @param position default slider position for the selected row
     */
    private void showChannelPreview(double position) {
        Color reference = ColorCorrectionOptions.sampleChannel((int) position);
        if (!reference.equals(GuiSingleton.getInstance().selectedChannel)) {
            setPreviewSample(position);
        }
        showPreview(reference);
    }

    /**
     * Draws the selected test pattern with the current calibration and saturation preset.
     *
     * @param channel chromatic color row or a white, gray, or LED layout reference
     */
    private void showPreview(Color channel) {
        GuiSingleton gui = GuiSingleton.getInstance();
        if (!channel.equals(gui.selectedChannel)) {
            boolean grayscale = Color.GRAY.equals(channel) || Color.WHITE.equals(channel);
            halfFullSaturation.setDisable(grayscale);
            if (grayscale && latencyTestToggle.isSelected()) {
                latencyTestToggle.setSelected(false);
                latencyTest();
            }
            gui.selectedChannel = channel;
            setLabelClass();
        }
        testCanvas.drawTestShapes(MainSingleton.getInstance().config, halfFullSaturation.getSelectionModel().getSelectedIndex());
    }

    /**
     * Set HSL value
     *
     * @param redChannel        slider value
     * @param yellowChannel     slider value
     * @param greenChannel      slider value
     * @param cyanChannel       slider value
     * @param blueChannel       slider value
     * @param magentaChannel    slider value
     * @param saturationChannel slider value
     */
    private void initListeners(Slider redChannel, Slider yellowChannel, Slider greenChannel, Slider cyanChannel, Slider blueChannel, Slider magentaChannel, Slider saturationChannel) {
        redChannel.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if ((event.getCode() == KeyCode.RIGHT || event.getCode() == KeyCode.LEFT) && redChannel.isFocused()) {
                setRedChannel();
            }
        });
        redChannel.setOnMouseReleased(_ -> setRedChannel());
        redLabel.setOnMouseReleased(_ -> setRedChannel());
        yellowChannel.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if ((event.getCode() == KeyCode.RIGHT || event.getCode() == KeyCode.LEFT) && yellowChannel.isFocused()) {
                setYellowChannel();
            }
        });
        yellowChannel.setOnMouseReleased(_ -> setYellowChannel());
        yellowLabel.setOnMouseReleased(_ -> setYellowChannel());
        greenChannel.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if ((event.getCode() == KeyCode.RIGHT || event.getCode() == KeyCode.LEFT) && greenChannel.isFocused()) {
                setGreenChannel();
            }
        });
        greenChannel.setOnMouseReleased(_ -> setGreenChannel());
        greenLabel.setOnMouseReleased(_ -> setGreenChannel());
        cyanChannel.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if ((event.getCode() == KeyCode.RIGHT || event.getCode() == KeyCode.LEFT) && cyanChannel.isFocused()) {
                setCyanChannel();
            }
        });
        cyanChannel.setOnMouseReleased(_ -> setCyanChannel());
        cyanLabel.setOnMouseReleased(_ -> setCyanChannel());
        blueChannel.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if ((event.getCode() == KeyCode.RIGHT || event.getCode() == KeyCode.LEFT) && blueChannel.isFocused()) {
                setBlueChannel();
            }
        });
        blueChannel.setOnMouseReleased(_ -> setBlueChannel());
        blueLabel.setOnMouseReleased(_ -> setBlueChannel());
        magentaChannel.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if ((event.getCode() == KeyCode.RIGHT || event.getCode() == KeyCode.LEFT) && magentaChannel.isFocused()) {
                setMagentaChannel();
            }
        });
        magentaChannel.setOnMouseReleased(_ -> setMagentaChannel());
        magentaLabel.setOnMouseReleased(_ -> setMagentaChannel());
        greyChannel.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
            if ((event.getCode() == KeyCode.RIGHT || event.getCode() == KeyCode.LEFT) && greyChannel.isFocused()) {
                setGreyLightness();
            }
        });
        greyChannel.setOnMouseReleased(_ -> setGreyLightness());
        if (saturationChannel != null) {
            saturationChannel.addEventFilter(KeyEvent.KEY_RELEASED, event -> {
                if ((event.getCode() == KeyCode.RIGHT || event.getCode() == KeyCode.LEFT) && saturationChannel.isFocused()) {
                    setMasterChannel();
                }
            });
            saturationChannel.setOnMouseReleased(_ -> setMasterChannel());
        }
        masterLabel.setOnMouseReleased(_ -> setMasterChannel());
    }

    /**
     * Opens the grayscale preview for gray samples and the temperature preview for hues or full white.
     *
     * @param channel calibration channel at the current test slider position
     */
    private void setWhiteGreyValue(Color channel) {
        if (Color.GRAY.equals(channel)) {
            setGreyLightness();
        } else {
            setWhiteTemperature();
        }
    }

    /**
     * Updates the active color temperature and refreshes the white calibration pattern.
     */
    private void setWhiteTemperature() {
        settingsController.miscTabController.whiteTemp.setValue(whiteTemp.getValue());
        MainSingleton.getInstance().config.setWhiteTemperature(MiscTabOptions.storedWhiteTemperature(whiteTemp.getValue()));
        settingsController.miscTabController.turnOnLEDs(MainSingleton.getInstance().config, false);
        showChannelPreview(ColorCorrectionOptions.SAMPLE_SLIDER.max());
    }

    /**
     * Enables live RGB and highlight edits on the instance sending the LED frames.
     * Switching modes keeps the current sample visible for comparison.
     */
    private void initWhiteBalanceControls() {
        // The instance that sends the combined frame owns the shared strip's calibration.
        if (CommonUtility.isSingleDeviceOtherInstance()) {
            whiteBalanceSliders.setManaged(false);
            whiteBalanceSliders.setVisible(false);
            whiteBalanceRow.setPrefHeight(0);
            whiteBalanceRow.setMaxHeight(0);
            return;
        }
        GuiManager.createTooltip(LabelKey.TOOLTIP_WHITE_BALANCE_HIGHLIGHTS, whiteBalanceHighlightsOnly);
        whiteBalanceHighlightsOnly.setOnAction(_ -> {
            updateWhiteBalance();
            showPreview(GuiSingleton.getInstance().selectedChannel);
        });
        whiteBalanceRedValue.textProperty().bind(whiteBalanceRed.valueProperty().asString("%.0f%%"));
        whiteBalanceGreenValue.textProperty().bind(whiteBalanceGreen.valueProperty().asString("%.0f%%"));
        whiteBalanceBlueValue.textProperty().bind(whiteBalanceBlue.valueProperty().asString("%.0f%%"));
        for (Slider slider : List.of(whiteBalanceRed, whiteBalanceGreen, whiteBalanceBlue)) {
            GuiManager.createTooltip(LabelKey.TOOLTIP_WHITE_BALANCE, slider);
            slider.valueProperty().addListener((_, _, _) -> {
                if (!updatingWhiteBalanceControls) {
                    updateWhiteBalance();
                    showChannelPreview(ColorCorrectionOptions.SAMPLE_SLIDER.max());
                }
            });
        }
    }

    /**
     * Loads the RGB sliders and highlight checkbox while suppressing live calibration updates.
     *
     * @param whiteBalance the active or restored gains and mode to display
     */
    private void setWhiteBalanceControls(WhiteBalance whiteBalance) {
        updatingWhiteBalanceControls = true;
        whiteBalanceRed.setValue(whiteBalance.red());
        whiteBalanceGreen.setValue(whiteBalance.green());
        whiteBalanceBlue.setValue(whiteBalance.blue());
        whiteBalanceHighlightsOnly.setSelected(whiteBalance.highlightsOnly());
        updatingWhiteBalanceControls = false;
    }

    /**
     * Stores the current RGB gains and highlight selection in the active configuration.
     */
    private void updateWhiteBalance() {
        Configuration config = MainSingleton.getInstance().config;
        ColorCorrectionOptions.applyWhiteBalance(config, whiteBalanceRed.getValue(), whiteBalanceGreen.getValue(),
                whiteBalanceBlue.getValue(), whiteBalanceHighlightsOnly.isSelected());
    }

    /**
     * Updates the grayscale correction and selects the gray test sample.
     */
    private void setGreyLightness() {
        updateHsl(Enums.ColorEnum.GREY, 0, 0, greyChannel.getValue());
        showChannelPreview(ColorCorrectionOptions.SAMPLE_GRAY_START + 50);
    }

    /**
     * Applies the red HSL controls and selects the red-sector preview.
     */
    private void setRedChannel() {
        updateHsl(Enums.ColorEnum.RED, redHue.getValue(), redSaturation.getValue(), redLightness.getValue());
        showChannelPreview(Enums.ColorEnum.RED.getVal());
    }

    /**
     * Applies the yellow HSL controls and selects the yellow-sector preview.
     */
    private void setYellowChannel() {
        updateHsl(Enums.ColorEnum.YELLOW, yellowHue.getValue(), yellowSaturation.getValue(), yellowLightness.getValue());
        showChannelPreview(Enums.ColorEnum.YELLOW.getVal());
    }

    /**
     * Applies the green HSL controls and selects the green-sector preview.
     */
    private void setGreenChannel() {
        updateHsl(Enums.ColorEnum.GREEN, greenHue.getValue(), greenSaturation.getValue(), greenLightness.getValue());
        showChannelPreview(Enums.ColorEnum.GREEN.getVal());
    }

    /**
     * Applies the cyan HSL controls and selects the cyan-sector preview.
     */
    private void setCyanChannel() {
        updateHsl(Enums.ColorEnum.CYAN, cyanHue.getValue(), cyanSaturation.getValue(), cyanLightness.getValue());
        showChannelPreview(Enums.ColorEnum.CYAN.getVal());
    }

    /**
     * Applies the blue HSL controls and selects the blue-sector preview.
     */
    private void setBlueChannel() {
        updateHsl(Enums.ColorEnum.BLUE, blueHue.getValue(), blueSaturation.getValue(), blueLightness.getValue());
        showChannelPreview(Enums.ColorEnum.BLUE.getVal());
    }

    /**
     * Applies the magenta HSL controls and selects the magenta-sector preview.
     */
    private void setMagentaChannel() {
        updateHsl(Enums.ColorEnum.MAGENTA, magentaHue.getValue(), magentaSaturation.getValue(), magentaLightness.getValue());
        showChannelPreview(Enums.ColorEnum.MAGENTA.getVal());
    }

    /**
     * Applies the master saturation and lightness controls and restores the LED layout pattern.
     */
    private void setMasterChannel() {
        updateHsl(Enums.ColorEnum.MASTER, 0, saturation.getValue(), saturationLightness.getValue());
        showPreview(Color.BLACK);
    }

    /**
     * Applies one desktop HSL row to the running configuration.
     *
     * @param channel    color range edited by the row
     * @param hue        hue shift in degrees
     * @param saturation saturation offset as a fraction
     * @param lightness  lightness in slider units
     */
    private void updateHsl(Enums.ColorEnum channel, double hue, double saturation, double lightness) {
        ColorCorrectionOptions.applyHsl(MainSingleton.getInstance().config,
                Map.of(channel, ColorCorrectionOptions.storedHsl(hue, saturation, lightness)));
    }

    /**
     * Highlights the active calibration row, sharing one label between white and gray samples.
     */
    private void setLabelClass() {
        if (GuiSingleton.getInstance().selectedChannel.equals(Color.RED)) {
            applyLabelClass(redLabel, Constants.CSS_STYLE_REDTEXT);
        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.YELLOW)) {
            applyLabelClass(yellowLabel, Constants.CSS_STYLE_YELLOWTEXT);
        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.GREEN)) {
            applyLabelClass(greenLabel, Constants.CSS_STYLE_GREENTEXT);
        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.CYAN)) {
            applyLabelClass(cyanLabel, Constants.CSS_STYLE_CYANTEXT);
        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.BLUE)) {
            applyLabelClass(blueLabel, Constants.CSS_STYLE_BLUETEXT);
        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.MAGENTA)) {
            applyLabelClass(magentaLabel, Constants.CSS_STYLE_MAGENTATEXT);
        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.BLACK)) {
            applyLabelClass(masterLabel, Constants.CSS_CLASS_LABEL);
        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.WHITE) || GuiSingleton.getInstance().selectedChannel.equals(Color.GRAY)) {
            applyLabelClass(whiteGreyLabel, Constants.CSS_CLASS_LABEL);
        }
    }

    /**
     * Set style class to a specific label
     *
     * @param label      where to apply styles
     * @param labelClass class to apply
     */
    private void applyLabelClass(Label label, String labelClass) {
        redLabel.getStyleClass().clear();
        yellowLabel.getStyleClass().clear();
        greenLabel.getStyleClass().clear();
        cyanLabel.getStyleClass().clear();
        blueLabel.getStyleClass().clear();
        magentaLabel.getStyleClass().clear();
        masterLabel.getStyleClass().clear();
        whiteGreyLabel.getStyleClass().clear();
        label.getStyleClass().add(Constants.CSS_CLASS_BOLD);
        label.getStyleClass().add(Constants.CSS_STYLE_UNDERLINE);
        label.getStyleClass().add(labelClass);
        redLabel.getStyleClass().add(Constants.CSS_CLASS_LABEL);
        yellowLabel.getStyleClass().add(Constants.CSS_CLASS_LABEL);
        greenLabel.getStyleClass().add(Constants.CSS_CLASS_LABEL);
        cyanLabel.getStyleClass().add(Constants.CSS_CLASS_LABEL);
        blueLabel.getStyleClass().add(Constants.CSS_CLASS_LABEL);
        magentaLabel.getStyleClass().add(Constants.CSS_CLASS_LABEL);
        masterLabel.getStyleClass().add(Constants.CSS_CLASS_LABEL);
        whiteGreyLabel.getStyleClass().add(Constants.CSS_CLASS_LABEL);
        whiteGreyLabel.getStyleClass().add(Constants.CSS_SMALL_LINE_SPACING);
    }

    /**
     * Loads the saved HSL settings and the active white balance into the dialog.
     *
     * @param currentConfig the saved profile supplying the HSL settings
     */
    public void initValuesFromSettingsFile(Configuration currentConfig) {
        initSaturationValues(currentConfig);
        initLightnessValues(currentConfig);
        initHueValues(currentConfig);
        setWhiteBalanceControls(MainSingleton.getInstance().config.getWhiteBalance());
        setTooltips();
    }

    /**
     * Init saturation values
     *
     * @param currentConfig from file
     */
    private void initSaturationValues(Configuration currentConfig) {
        redSaturation.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.RED).getSaturation());
        yellowSaturation.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.YELLOW).getSaturation());
        greenSaturation.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.GREEN).getSaturation());
        cyanSaturation.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.CYAN).getSaturation());
        blueSaturation.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.BLUE).getSaturation());
        magentaSaturation.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.MAGENTA).getSaturation());
        saturation.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.MASTER).getSaturation());
    }

    /**
     * Loads stored lightness adjustments into the desktop sliders in display units.
     *
     * @param currentConfig profile supplying the per-channel, grayscale, and master lightness adjustments
     */
    private void initLightnessValues(Configuration currentConfig) {
        redLightness.setValue(ColorCorrectionOptions.sliderLightness(currentConfig.getHueMap().get(Enums.ColorEnum.RED)));
        yellowLightness.setValue(ColorCorrectionOptions.sliderLightness(currentConfig.getHueMap().get(Enums.ColorEnum.YELLOW)));
        greenLightness.setValue(ColorCorrectionOptions.sliderLightness(currentConfig.getHueMap().get(Enums.ColorEnum.GREEN)));
        cyanLightness.setValue(ColorCorrectionOptions.sliderLightness(currentConfig.getHueMap().get(Enums.ColorEnum.CYAN)));
        blueLightness.setValue(ColorCorrectionOptions.sliderLightness(currentConfig.getHueMap().get(Enums.ColorEnum.BLUE)));
        magentaLightness.setValue(ColorCorrectionOptions.sliderLightness(currentConfig.getHueMap().get(Enums.ColorEnum.MAGENTA)));
        saturationLightness.setValue(ColorCorrectionOptions.sliderLightness(currentConfig.getHueMap().get(Enums.ColorEnum.MASTER)));
        greyChannel.setValue(ColorCorrectionOptions.sliderLightness(currentConfig.getHueMap().get(Enums.ColorEnum.GREY)));
    }

    /**
     * Init hue values
     *
     * @param currentConfig from file
     */
    private void initHueValues(Configuration currentConfig) {
        redHue.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.RED).getHue());
        yellowHue.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.YELLOW).getHue());
        greenHue.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.GREEN).getHue());
        cyanHue.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.CYAN).getHue());
        blueHue.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.BLUE).getHue());
        magentaHue.setValue(currentConfig.getHueMap().get(Enums.ColorEnum.MAGENTA).getHue());
    }

    /**
     * Update led config param
     */
    public void updateLedConfigParam() {
        settingsController.ledsConfigTabController.topLed.setText(String.valueOf(MainSingleton.getInstance().config.getTopLed()));
        settingsController.ledsConfigTabController.rightLed.setText(String.valueOf(MainSingleton.getInstance().config.getRightLed()));
        settingsController.ledsConfigTabController.bottomRightLed.setText(String.valueOf(MainSingleton.getInstance().config.getBottomRightLed()));
        settingsController.ledsConfigTabController.bottomRowLed.setText(String.valueOf(MainSingleton.getInstance().config.getBottomRowLed()));
        settingsController.ledsConfigTabController.bottomLeftLed.setText(String.valueOf(MainSingleton.getInstance().config.getBottomLeftLed()));
        settingsController.ledsConfigTabController.leftLed.setText(String.valueOf(MainSingleton.getInstance().config.getLeftLed()));
    }

    /**
     * Save and close color correction dialog
     *
     * @param e event
     */
    @FXML
    public void saveAndClose(InputEvent e) {
        stopLatencyTest();
        settingsController.injectColorCorrectionController(this);
        copyCustomZonesToOtherRatios();
        settingsController.save(e);
        Stage settingsStage = (Stage) settingsController.ledsConfigTab.getScene().getWindow();
        settingsStage.setAlwaysOnTop(false);
        testCanvas.hideCanvas();
        CommonUtility.closeCurrentStage(e);
    }

    /**
     * Copy custom zones to other ratios
     */
    private void copyCustomZonesToOtherRatios() {
        Configuration config = MainSingleton.getInstance().config;
        Map<String, LinkedHashMap<Integer, LEDCoordinate>> ledMatrix = config.getLedMatrix();
        Enums.AspectRatio currentAspectRatio = LocalizedEnum.fromBaseStr(Enums.AspectRatio.class, config.getDefaultLedMatrix());
        Map<Integer, LEDCoordinate> sourceMap = ledMatrix.get(currentAspectRatio.getBaseI18n());
        if (sourceMap == null) return;
        for (Enums.AspectRatio targetAspect : Enums.AspectRatio.values()) {
            // Skip if it's the same aspect ratio as the source
            if (targetAspect == currentAspectRatio) continue;
            Map<Integer, LEDCoordinate> targetMap = ledMatrix.get(targetAspect.getBaseI18n());
            if (targetMap == null) continue;
            // Copy all custom zones from the current aspect ratio to the others
            for (Map.Entry<Integer, LEDCoordinate> entry : sourceMap.entrySet()) {
                LEDCoordinate led = entry.getValue();
                // Skip if it's a common zone (shared across all aspect ratios)
                if (!CommonUtility.isCommonZone(led.getZone())) {
                    // Deep clone to avoid shared object references
                    LEDCoordinate copy = CommonUtility.deepClone(led, LEDCoordinate.class);
                    targetMap.put(entry.getKey(), copy);
                }
            }
        }
    }

    /**
     * Copies the active HSL calibration into the configuration being saved by the settings controller.
     *
     * @param config destination profile receiving the active HSL calibration
     */
    @FXML
    public void save(Configuration config) {
        stopLatencyTest();
        config.setHueMap(MainSingleton.getInstance().config.getHueMap());
    }

    /**
     * Save button from main controller
     */
    @FXML
    public void latencyTest() {
        if (latencyTestToggle.isSelected()) {
            latencyTestSpeed.setDisable(false);
            setRedChannel();
            animationTimer = new AnimationTimer() {
                private long lastUpdate = 0;

                @Override
                public void handle(long now) {
                    now = now / (latencyTestMilliseconds * 1_000_000L);
                    if (now - lastUpdate >= 1) {
                        lastUpdate = now;
                        if (GuiSingleton.getInstance().selectedChannel.equals(Color.RED)) {
                            setYellowChannel();
                        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.YELLOW)) {
                            setGreenChannel();
                        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.GREEN)) {
                            setCyanChannel();
                        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.CYAN)) {
                            setBlueChannel();
                        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.BLUE)) {
                            setMagentaChannel();
                        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.MAGENTA)) {
                            setMasterChannel();
                        } else if (GuiSingleton.getInstance().selectedChannel.equals(Color.BLACK)) {
                            setRedChannel();
                        }
                    }
                }
            };
            animationTimer.start();
        } else {
            latencyTestSpeed.setDisable(true);
            stopLatencyTest();
        }
    }

    /**
     * Show settings dialog
     */
    @FXML
    public void showTooltip() {
        if (!testCanvas.isTooltipVisible()) {
            testCanvas.setTooltipVisible(true);
            testCanvas.drawTooltip(testCanvas.getGc());
        } else {
            testCanvas.setTooltipVisible(false);
            testCanvas.drawTestShapes(MainSingleton.getInstance().config, halfFullSaturation.getSelectionModel().getSelectedIndex());
        }
    }

    /**
     * Show overlay
     */
    @FXML
    public void showOverlay() {
        Stage colorDialog = GuiSingleton.getInstance().getColorDialog();
        if (GuiSingleton.getInstance().rleVisualMapVisible) {
            testCanvas.stopOverlayOnlyMode();
            if (colorDialog != null) {
                colorDialog.setAlwaysOnTop(true);
                colorDialog.show();
            }
        } else {
            GrabberSingleton.getInstance().losslessCompressionLog = true;
            GuiSingleton.getInstance().rleVisualMapVisible = true;
            testCanvas.injectColorDialogController();
            if (testCanvas.getColorCorrectionDialogController() != null) {
                testCanvas.getColorCorrectionDialogController().stopLatencyTest();
            }
            testCanvas.startOverlayOnlyMode();
            testCanvas.drawTestShapes(MainSingleton.getInstance().config, 0);
            if (colorDialog != null) {
                colorDialog.hide();
            }
        }
    }

    /**
     * Show live capture image from screen capture or USB video
     */
    @FXML
    public void showLivevCapture(InputEvent e) {
        GuiSingleton.getInstance().setShowLiveCapture(!GuiSingleton.getInstance().isShowLiveCapture());
        stopLatencyTest();
        // Stop the capture timeline and exit overlay only mode, then hide the canvas stage
        // (do not close it: closing it mid render frame orphans the NGCanvas and exhausts the Prism texture pool).
        // The new canvas reuses the same stage via show().
        testCanvas.stopForRecreate();
        testCanvas.stage.hide();
        if (!MainSingleton.getInstance().RUNNING) {
            PipelineManager.restartCapture(CommonUtility::run);
        }
        CommonUtility.delayMilliseconds(() -> MainSingleton.getInstance().guiManager.showColorCorrectionDialog(settingsController, e), 100);
    }

    /**
     * Show settings dialog
     */
    @FXML
    public void showSettings() {
        settingsController.injectColorCorrectionController(this);
        Stage settingsStage = (Stage) settingsController.ledsConfigTab.getScene().getWindow();
        settingsStage.setAlwaysOnTop(true);
        MainSingleton.getInstance().guiManager.showSettingsDialog(false);
    }

    /**
     * Stop latency test executor
     */
    public void stopLatencyTest() {
        if (animationTimer != null) {
            animationTimer.stop();
        }
    }

    /**
     * Resets the LED layout, color controls, and preview sample, then displays the LED layout pattern.
     */
    @FXML
    public void reset() {
        Configuration c = CommonUtility.deepClone(testCanvas.getConfigHistory().getFirst(), Configuration.class);
        if (whiteBalanceSliders.isManaged()) {
            c.setWhiteBalance(WhiteBalance.NEUTRAL);
        }
        setConfig(c);
        int oldLedNumber = MainSingleton.getInstance().ledNumber;
        resetLedMatrix();
        if (oldLedNumber != MainSingleton.getInstance().ledNumber) {
            if (MainSingleton.getInstance().RUNNING) {
                PipelineManager.restartCapture(CommonUtility::run);
            }
        }
        testCanvas.getInteractionHandler().getSelectedLeds().clear();
        useHalfSaturation = false;
        halfFullSaturation.setValue(halfFullSaturation.getItems().getFirst());
        c.setHueMap(initHSLMap());
        initSaturationValues(c);
        initLightnessValues(c);
        initHueValues(c);
        whiteTemp.setValue(Constants.DEFAULT_WHITE_TEMP * 100);
        setWhiteTemperature();
        setPreviewSample(ColorCorrectionOptions.SAMPLE_SLIDER.neutral());
        showPreview(Color.BLACK);
    }

    /**
     * Back button for test canvas, using history
     */
    public void back() throws CloneNotSupportedException {
        int position = testCanvas.getConfigHistory().size() - testCanvas.getConfigHistoryIdx();
        Configuration c = CommonUtility.deepClone(testCanvas.getConfigHistory().get(position), Configuration.class);
        setConfig(c);
        FireflyLuciferin.setLedNumber(c.getDefaultLedMatrix());
    }

    /**
     * Installs a configuration snapshot and refreshes the layout and white-balance controls.
     *
     * @param c configuration snapshot to restore
     */
    private void setConfig(Configuration c) {
        MainSingleton.getInstance().setConfig(c);
        setWhiteBalanceControls(c.getWhiteBalance());
        settingsController.ledsConfigTabController.topLed.setText(String.valueOf(c.getTopLed()));
        settingsController.ledsConfigTabController.rightLed.setText(String.valueOf(c.getRightLed()));
        settingsController.ledsConfigTabController.bottomRightLed.setText(String.valueOf(c.getBottomRightLed()));
        settingsController.ledsConfigTabController.bottomRowLed.setText(String.valueOf(c.getBottomRowLed()));
        settingsController.ledsConfigTabController.bottomLeftLed.setText(String.valueOf(c.getBottomLeftLed()));
        settingsController.ledsConfigTabController.leftLed.setText(String.valueOf(c.getLeftLed()));
        settingsController.ledsConfigTabController.splitBottomMargin.setValue(String.valueOf(c.getSplitBottomMargin()));
        settingsController.ledsConfigTabController.gapTypeTopBottom.setValue(String.valueOf(c.getGapTypeTopBottom()));
        settingsController.ledsConfigTabController.gapTypeSide.setValue(String.valueOf(c.getGapTypeSide()));
        settingsController.ledsConfigTabController.grabberSide.setValue(String.valueOf(c.getGrabberSide()));
        settingsController.ledsConfigTabController.grabberAreaTopBottom.setValue(String.valueOf(c.getGrabberAreaTopBottom()));
        settingsController.ledsConfigTabController.ledStartOffset.setValue(String.valueOf(c.getLedStartOffset()));
    }

    /**
     * led matrix all sliders
     */
    public void resetLedMatrix() {
        settingsController.resetLedMatrix();
    }

    /**
     * Close color correction dialog
     *
     * @param e event
     */
    @FXML
    public void close(InputEvent e) {
        Configuration c = CommonUtility.deepClone(testCanvas.getConfigHistory().getFirst(), Configuration.class);
        setConfig(c);
        FireflyLuciferin.setLedNumber(c.getDefaultLedMatrix());
        stopLatencyTest();
        testCanvas.hideCanvas();
        Stage settingsStage = (Stage) settingsController.ledsConfigTab.getScene().getWindow();
        settingsStage.setAlwaysOnTop(false);
        GuiSingleton.getInstance().setShowLiveCapture(false);
        CommonUtility.closeCurrentStage(e);
    }

    /**
     * Set form tooltips
     */
    void setTooltips() {
        setSaturationTooltips();
        setLightnessTooltips();
        setHueTooltips();
        GuiManager.createTooltip(LabelKey.TOOLTIP_HALF_SATURATION, halfFullSaturation);
        GuiManager.createTooltip(LabelKey.TOOLTIP_HUE_MONITOR_SLIDER, hueMonitorSlider);
        GuiManager.createTooltip(LabelKey.TOOLTIP_WHITE_TEMP, whiteTemp);
        GuiManager.createTooltip(LabelKey.TOOLTIP_LATENCY_TEST, latencyTestToggle);
        GuiManager.createTooltip(LabelKey.TOOLTIP_LATENCY_TEST_SPEED, latencyTestSpeed);
        GuiManager.createTooltip(LabelKey.TOOLTIP_SETTINGS, settingsBtn);
        GuiManager.createTooltip(LabelKey.TOOLTIP_CD_INFO, tooltipBtn);
        GuiManager.createTooltip(LabelKey.TOOLTIP_OVERLAY, overlayBtn);
        GuiManager.createTooltip(LabelKey.TOOLTIP_LIVE_CAPTURE, liveCaptureBtn);
    }

    /**
     * Set saturation tooltips
     */
    private void setSaturationTooltips() {
        GuiManager.createTooltip(LabelKey.TOOLTIP_RED_SATURATION, redSaturation);
        GuiManager.createTooltip(LabelKey.TOOLTIP_YELLOW_SATURATION, yellowSaturation);
        GuiManager.createTooltip(LabelKey.TOOLTIP_GREEN_SATURATION, greenSaturation);
        GuiManager.createTooltip(LabelKey.TOOLTIP_CYAN_SATURATION, cyanSaturation);
        GuiManager.createTooltip(LabelKey.TOOLTIP_BLUE_SATURATION, blueSaturation);
        GuiManager.createTooltip(LabelKey.TOOLTIP_MAGENTA_SATURATION, magentaSaturation);
        GuiManager.createTooltip(LabelKey.TOOLTIP_SATURATION, saturation);
    }

    /**
     * Set Lightness tooltips
     */
    private void setLightnessTooltips() {
        GuiManager.createTooltip(LabelKey.TOOLTIP_RED_LIGHTNESS, redLightness);
        GuiManager.createTooltip(LabelKey.TOOLTIP_YELLOW_LIGHTNESS, yellowLightness);
        GuiManager.createTooltip(LabelKey.TOOLTIP_GREEN_LIGHTNESS, greenLightness);
        GuiManager.createTooltip(LabelKey.TOOLTIP_CYAN_LIGHTNESS, cyanLightness);
        GuiManager.createTooltip(LabelKey.TOOLTIP_BLUE_LIGHTNESS, blueLightness);
        GuiManager.createTooltip(LabelKey.TOOLTIP_MAGENTA_LIGHTNESS, magentaLightness);
        GuiManager.createTooltip(LabelKey.TOOLTIP_LIGHTNESS, saturationLightness);
        GuiManager.createTooltip(LabelKey.TOOLTIP_GREY_LIGHTNESS, greyChannel);
    }

    /**
     * Set hue tooltips
     */
    private void setHueTooltips() {
        GuiManager.createTooltip(LabelKey.TOOLTIP_RED_HUE, redHue);
        GuiManager.createTooltip(LabelKey.TOOLTIP_YELLOW_HUE, yellowHue);
        GuiManager.createTooltip(LabelKey.TOOLTIP_GREEN_HUE, greenHue);
        GuiManager.createTooltip(LabelKey.TOOLTIP_CYAN_HUE, cyanHue);
        GuiManager.createTooltip(LabelKey.TOOLTIP_BLUE_HUE, blueHue);
        GuiManager.createTooltip(LabelKey.TOOLTIP_MAGENTA_HUE, magentaHue);
    }

}
