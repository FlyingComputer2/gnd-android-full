# TX16S sample configuration

This GND-TX16S-1 sample uses EdgeTX SD 2.12.3 and MODEL01. It includes all eight switch slots, video-first display, CSV logging with automatic storage selection, and the full SD assets. The active radio and model use the placeholder registration ID GNDSAMPL. Three recovery files were omitted.

## Assemble the ZIP

Download the three parts into one directory. Run the command there and transfer the resulting GND-sample.zip to your phone.

On Linux or macOS

```sh
cat GND-sample.zip.part00 GND-sample.zip.part01 GND-sample.zip.part02 > GND-sample.zip
```

On Windows in Command Prompt

```bat
copy /b GND-sample.zip.part00+GND-sample.zip.part01+GND-sample.zip.part02 GND-sample.zip
```

The assembled ZIP is 28,450,431 bytes. Its SHA-256 is `5b83291431cd485df45a11daa252330ae42b2acb14cb4a31d39fdadcc874c267`.

## Import in GND

**Import replaces all active SD files and GND preferences included in the backup.** Secure and disarm the rover. Use **Export config** first and keep the backup outside the active SD folder.

Choose **Import config**, confirm PWR off and select the assembled ZIP. Restart with PWR and verify MODEL01, switch assignments, channel outputs and failsafe before driving.
