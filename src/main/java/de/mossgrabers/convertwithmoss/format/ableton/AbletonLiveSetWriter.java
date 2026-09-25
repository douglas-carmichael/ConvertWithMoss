// Written by Jürgen Moßgraber - mossgrabers.de
// (c) 2019-2026
// Licensed under LGPLv3 - http://www.gnu.org/licenses/lgpl-3.0.txt

package de.mossgrabers.convertwithmoss.format.ableton;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

import de.mossgrabers.convertwithmoss.core.IInstrumentSource;
import de.mossgrabers.tools.XMLUtils;
import de.mossgrabers.tools.ui.Functions;


/**
 * Writes a Live Set (*.als) of Ableton Live 12 with one MIDI track for each instrument. A track
 * plays one Sampler device, which is created from the same template as a Sampler preset, and
 * receives the MIDI channel of the instrument. The Live Set is assembled from the template of an
 * empty Live Set and the template of a track. Every automation and modulation target of a Live
 * Set carries an ID which is unique in the Live Set, therefore the IDs of the tracks and their
 * devices are numbered when a track is added, continuing after the IDs of the Live Set template.
 *
 * @author Jürgen Moßgraber
 */
public class AbletonLiveSetWriter
{
    private static final String  TEMPLATE_FOLDER      = "de/mossgrabers/convertwithmoss/templates/als/";
    /** The tags whose ID attribute identifies an automation or modulation target of the Live Set. */
    private static final Pattern POINTEE_ID           = Pattern.compile ("<(?:AutomationTarget|[A-Za-z]*ModulationTarget|Pointee|ControllerTargets\\.\\d+) Id=\"(\\d+)\"");
    private static final Pattern ID_ATTRIBUTE         = Pattern.compile (" Id=\"(\\d+)\"");
    private static final Pattern DEVICE_TAG           = Pattern.compile ("<MultiSampler(?: Id=\"\\d+\")?>");
    /** The first ID of the tracks; the tracks of a Live Set are numbered separately. */
    private static final int     FIRST_TRACK_ID       = 8;
    /** The number of colors of the palette of Live. */
    private static final int     NUMBER_OF_COLORS     = 70;
    /** The depth of the device in the track, the number of tabs to indent its lines. */
    private static final String  DEVICE_INDENTATION   = "\t\t\t\t\t\t";
    /** The lowest volume of a track (-70 dB). */
    private static final double  MIN_TRACK_VOLUME     = 0.0003162277571;
    /** The highest volume of a track (+6 dB). */
    private static final double  MAX_TRACK_VOLUME     = 1.99526238;

    private static final String  MIDI_INPUT_ALL       = "MidiIn/External.All/";
    private static final String  MIDI_INPUT_NONE      = "MidiIn/None";

    private final String         setTemplate;
    private final String         trackTemplate;
    private final List<String>   tracks               = new ArrayList<> ();
    private int                  nextPointeeId;


    /**
     * Constructor.
     *
     * @throws IOException The templates could not be read
     */
    public AbletonLiveSetWriter () throws IOException
    {
        this.setTemplate = Functions.textFileFor (TEMPLATE_FOLDER + "ALS12-Template.xml");
        this.trackTemplate = Functions.textFileFor (TEMPLATE_FOLDER + "ALS12-MidiTrack-Template.xml");

        // Continue after the IDs of the Live Set template
        final Matcher matcher = ID_ATTRIBUTE.matcher (this.setTemplate);
        int maxId = 0;
        while (matcher.find ())
            maxId = Math.max (maxId, Integer.parseInt (matcher.group (1)));
        this.nextPointeeId = maxId + 1;
    }


    /**
     * Add a MIDI track which plays a Sampler device.
     *
     * @param name The name of the track
     * @param device The XML code of the Sampler device
     * @param midiChannel The MIDI channel which the track receives in the range of [0..15],
     *            {@link IInstrumentSource#MIDI_CHANNEL_OFF} for no input and all other values for
     *            all channels
     * @param gain The gain of the track in dB, limited to the range of the track volume
     * @param panning The panning of the track in the range of [-1..1]
     */
    public void addTrack (final String name, final String device, final int midiChannel, final double gain, final double panning)
    {
        final int index = this.tracks.size ();
        final String escapedName = XMLUtils.escapeAttribute (name);

        final String midiInputTarget;
        final String midiInputUpper;
        final String midiInputLower;
        if (midiChannel == IInstrumentSource.MIDI_CHANNEL_OFF)
        {
            midiInputTarget = MIDI_INPUT_NONE;
            midiInputUpper = "No Input";
            midiInputLower = "";
        }
        else if (midiChannel >= 0 && midiChannel < 16)
        {
            midiInputTarget = MIDI_INPUT_ALL + midiChannel;
            midiInputUpper = "All Ins";
            midiInputLower = "Ch. " + (midiChannel + 1);
        }
        else
        {
            midiInputTarget = MIDI_INPUT_ALL + "-1";
            midiInputUpper = "Ext: All Ins";
            midiInputLower = "";
        }

        final double volume = Math.clamp (Math.pow (10, gain / 20.0), MIN_TRACK_VOLUME, MAX_TRACK_VOLUME);

        // The device of a track carries the index of the device in the chain
        final String deviceWithId = DEVICE_TAG.matcher (device).replaceFirst ("<MultiSampler Id=\"0\">");
        final String indentedDevice = DEVICE_INDENTATION + deviceWithId.stripTrailing ().replace ("\n", "\n" + DEVICE_INDENTATION);

        String track = this.trackTemplate;
        track = track.replace ("%TRACK_ID%", Integer.toString (FIRST_TRACK_ID + index));
        track = track.replace ("%TRACK_NAME%", escapedName);
        track = track.replace ("%TRACK_COLOR%", Integer.toString (index % NUMBER_OF_COLORS));
        track = track.replace ("%TRACK_INDEX%", Integer.toString (index + 1));
        track = track.replace ("%MIDI_INPUT_TARGET%", midiInputTarget);
        track = track.replace ("%MIDI_INPUT_UPPER%", midiInputUpper);
        track = track.replace ("%MIDI_INPUT_LOWER%", midiInputLower);
        track = track.replace ("%TRACK_VOLUME%", formatDouble (volume));
        track = track.replace ("%TRACK_PAN%", formatDouble (Math.clamp (panning, -1, 1)));
        track = track.replace ("%DEVICE%", indentedDevice);
        this.tracks.add (this.numberPointees (track));
    }


    /**
     * Get the number of added tracks.
     *
     * @return The number of tracks
     */
    public int getNumberOfTracks ()
    {
        return this.tracks.size ();
    }


    /**
     * Create the XML document of the Live Set.
     *
     * @return The XML code
     */
    public String createDocument ()
    {
        String document = this.setTemplate.replace ("%TRACKS%", String.join ("\n", this.tracks));
        document = document.replace ("%NEXT_POINTEE_ID%", Integer.toString (this.nextPointeeId));
        return document;
    }


    /**
     * Write the Live Set, which is the XML document compressed with GZIP.
     *
     * @param setFile The file to write
     * @throws IOException The file could not be written
     */
    public void write (final File setFile) throws IOException
    {
        try (final GZIPOutputStream out = new GZIPOutputStream (new FileOutputStream (setFile)))
        {
            out.write (this.createDocument ().getBytes (StandardCharsets.UTF_8));
        }
    }


    /**
     * Number the automation and modulation targets of a track with the next free IDs.
     *
     * @param track The XML code of the track
     * @return The XML code with the numbered targets
     */
    private String numberPointees (final String track)
    {
        final Matcher matcher = POINTEE_ID.matcher (track);
        final StringBuilder result = new StringBuilder (track.length ());
        while (matcher.find ())
        {
            final String tag = matcher.group ();
            final String numberedTag = tag.substring (0, tag.length () - matcher.group (1).length () - 1) + this.nextPointeeId + "\"";
            this.nextPointeeId++;
            matcher.appendReplacement (result, Matcher.quoteReplacement (numberedTag));
        }
        matcher.appendTail (result);
        return result.toString ();
    }


    private static String formatDouble (final double value)
    {
        if (value == Math.rint (value))
            return Integer.toString ((int) value);
        return String.format (Locale.US, "%.10f", Double.valueOf (value)).replaceAll ("\\.?0+$", "");
    }
}
