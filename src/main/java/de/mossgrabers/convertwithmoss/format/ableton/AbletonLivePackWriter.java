// Written by Jürgen Moßgraber - mossgrabers.de
// (c) 2019-2026
// Licensed under LGPLv3 - http://www.gnu.org/licenses/lgpl-3.0.txt

package de.mossgrabers.convertwithmoss.format.ableton;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.mossgrabers.convertwithmoss.file.AudioFileUtils;
import de.mossgrabers.convertwithmoss.format.ableton.AbletonBinaryDecoder.DecodedObject;
import de.mossgrabers.convertwithmoss.format.ableton.AbletonBinaryEncoder.Field;
import de.mossgrabers.convertwithmoss.format.ableton.AbletonBinaryEncoder.Type;
import de.mossgrabers.convertwithmoss.format.wav.WavFileSampleData;
import de.mossgrabers.tools.ui.Functions;


/**
 * Writes a Live Pack (*.alp) of Ableton Live, the counterpart of {@link AbletonLivePack}. The pack
 * is written like Live writes a pack which it creates from a project: the file starts with 'pl-a'
 * and the position of the table of contents, the content of the files follows, and the table of
 * contents at the end describes the tree of the files and folders below a root folder, which is
 * named like the project. Samples are compressed with FLAC and carry '.flac' after their original
 * name, all other files are stored as they are. The content of a file is written to the pack as
 * soon as it is added, the table of contents when the writer is closed.
 *
 * @author Jürgen Moßgraber
 */
public class AbletonLivePackWriter implements Closeable
{
    private static final byte []    PACK_ID                   =
    {
        'p',
        'l',
        '-',
        'a'
    };
    private static final int        HEADER_SIZE               = 12;
    private static final String     FLAC_ENDING               = ".flac";
    /** The Live version which Live itself requires for a pack which it creates from a project. */
    private static final String     MINIMAL_VERSION           = "8.0";
    /** The type of a pack which contains a project. */
    private static final int        PACKAGE_TYPE_PROJECT      = 3;

    private static final String     TYPE_VERSION_INFO         = "PackageSoftwareVersionRequirementInfo";
    private static final String     TYPE_CONTENT_INFO         = "PackageContentInfo";
    private static final String     TYPE_ITEM                 = "PackageItem";
    private static final String     TYPE_METADATA             = "MetadataRec";
    private static final String     TYPE_ITEM_LIST            = "List<PackageItem>";
    private static final String     TYPE_METADATA_SLOT        = "Slot<MetadataRec>";
    private static final String     TYPE_METADATA_ITEM_LIST   = "List<MetadataItem>";
    private static final String     TYPE_DESCRIPTION_LIST     = "List<LocalizedPackageDescription>";

    private static final String     FIELD_MINIMAL_VERSION     = "MinimalVersion";
    private static final String     FIELD_NAME                = "Name";
    private static final String     FIELD_MOD_DATE            = "ModDate";
    private static final String     FIELD_CHILDREN            = "Children";
    private static final String     FIELD_IS_DIR              = "IsDir";
    private static final String     FIELD_INSERT_VERSION_DIR  = "InsertVersionSubdir";
    private static final String     FIELD_OFFSET              = "FileDataOffset";
    private static final String     FIELD_SIZE                = "FileSize";
    private static final String     FIELD_ORIGINAL_SIZE       = "OriginalSize";
    private static final String     FIELD_IS_COMPRESSED       = "IsCompressed";
    private static final String     FIELD_METADATA            = "Metadata";
    private static final String     FIELD_METADATA_ONLY       = "MetadataOnly";

    /** The definitions of the record which states the required Live version. */
    private static final List<Type> VERSION_DEFINITIONS       = List.of (new Type (TYPE_VERSION_INFO, List.of (Field.of (FIELD_MINIMAL_VERSION, AbletonBinaryEncoder.TYPE_STRING))));

    /** The definitions of the record which describes the content, in the order in which Live writes them. */
    private static final List<Type> CONTENT_DEFINITIONS       = List.of (Type.generic (TYPE_METADATA_ITEM_LIST), new Type (TYPE_METADATA, List.of (Field.of ("Items", TYPE_METADATA_ITEM_LIST), Field.of ("ScannerVersion", AbletonBinaryEncoder.TYPE_INTEGER))), new Type (TYPE_CONTENT_INFO, List.of (Field.of ("PackageType", AbletonBinaryEncoder.TYPE_INTEGER), Field.of ("OriginalName", AbletonBinaryEncoder.TYPE_STRING), Field.of ("Vendor", AbletonBinaryEncoder.TYPE_STRING), Field.of ("Product", AbletonBinaryEncoder.TYPE_STRING), Field.of ("ProductShortName", AbletonBinaryEncoder.TYPE_STRING), Field.of ("ProductIdString", AbletonBinaryEncoder.TYPE_STRING), Field.of ("PackageUniqueId", AbletonBinaryEncoder.TYPE_STRING), Field.of ("LocalName", AbletonBinaryEncoder.TYPE_STRING), Field.of ("LocalizedDescriptions", TYPE_DESCRIPTION_LIST), Field.of ("RootItem", TYPE_ITEM), Field.of ("Version", AbletonBinaryEncoder.TYPE_INTEGER), Field.of ("MajorVersion", AbletonBinaryEncoder.TYPE_INTEGER), Field.of ("Revision", AbletonBinaryEncoder.TYPE_INTEGER), Field.of ("OldName", AbletonBinaryEncoder.TYPE_STRING), Field.of ("InstallationState", AbletonBinaryEncoder.TYPE_INTEGER), Field.of ("IsUpdate", AbletonBinaryEncoder.TYPE_BOOLEAN), Field.of ("UpdatesAllDocuments", AbletonBinaryEncoder.TYPE_BOOLEAN), Field.of ("DependsOn", AbletonBinaryEncoder.TYPE_STRING), Field.of ("IsDead", AbletonBinaryEncoder.TYPE_BOOLEAN))), Type.generic (TYPE_ITEM_LIST), Type.generic (TYPE_METADATA_SLOT), new Type (TYPE_ITEM, List.of (Field.of (FIELD_NAME, AbletonBinaryEncoder.TYPE_STRING), Field.of (FIELD_MOD_DATE, AbletonBinaryEncoder.TYPE_INTEGER), Field.of (FIELD_CHILDREN, TYPE_ITEM_LIST), Field.of (FIELD_IS_DIR, AbletonBinaryEncoder.TYPE_BOOLEAN), Field.of (FIELD_INSERT_VERSION_DIR, AbletonBinaryEncoder.TYPE_BOOLEAN), Field.of (FIELD_OFFSET, AbletonBinaryEncoder.TYPE_LONG), Field.of (FIELD_SIZE, AbletonBinaryEncoder.TYPE_LONG), Field.of (FIELD_ORIGINAL_SIZE, AbletonBinaryEncoder.TYPE_LONG), Field.of (FIELD_IS_COMPRESSED, AbletonBinaryEncoder.TYPE_BOOLEAN), Field.of (FIELD_METADATA, TYPE_METADATA_SLOT), Field.of (FIELD_METADATA_ONLY, AbletonBinaryEncoder.TYPE_BOOLEAN))), Type.generic (TYPE_DESCRIPTION_LIST));

    private final RandomAccessFile  file;
    private final Item              root;
    private final long              modificationDate;
    private boolean                 closed                    = false;


    /**
     * A file or a folder of the pack.
     */
    private static class Item
    {
        final String            name;
        final boolean           isFolder;
        final Map<String, Item> children = new LinkedHashMap<> ();
        long                    offset;
        long                    size;
        long                    originalSize;
        boolean                 isCompressed;


        Item (final String name, final boolean isFolder)
        {
            this.name = name;
            this.isFolder = isFolder;
        }
    }


    /**
     * Constructor. Creates the pack file, an existing file is overwritten.
     *
     * @param packFile The pack file to write
     * @param rootFolderName The name of the root folder of the pack, which is the name of the
     *            project folder which Live creates when it installs the pack
     * @throws IOException The file could not be created
     */
    public AbletonLivePackWriter (final File packFile, final String rootFolderName) throws IOException
    {
        this.root = new Item (rootFolderName, true);
        this.modificationDate = System.currentTimeMillis () / 1000;
        this.file = new RandomAccessFile (packFile, "rw");
        try
        {
            this.file.setLength (0);
            // The position of the table of contents is filled in when the pack is closed
            this.file.write (new byte [HEADER_SIZE]);
        }
        catch (final IOException ex)
        {
            this.file.close ();
            throw ex;
        }
    }


    /**
     * Add a folder. The folders of the path are created as far as they do not exist.
     *
     * @param path The path of the folder relative to the root of the pack, the folders separated
     *            by '/'
     * @throws IOException The path leads to a file
     */
    public void addFolder (final String path) throws IOException
    {
        this.createItem (path, true);
    }


    /**
     * Add a file with the given content.
     *
     * @param path The path of the file relative to the root of the pack, the folders separated by
     *            '/'
     * @param content The content of the file
     * @throws IOException The content could not be written or the path exists already
     */
    public void addFile (final String path, final byte [] content) throws IOException
    {
        final Item item = this.createItem (path, false);
        item.offset = this.file.getFilePointer ();
        this.file.write (content);
        item.size = content.length;
    }


    /**
     * Add a copy of a file.
     *
     * @param path The path of the file relative to the root of the pack, the folders separated by
     *            '/'
     * @param source The file to copy
     * @throws IOException The file could not be read or written or the path exists already
     */
    public void addFile (final String path, final File source) throws IOException
    {
        final Item item = this.createItem (path, false);
        item.offset = this.file.getFilePointer ();
        try (final InputStream in = Files.newInputStream (source.toPath ()))
        {
            final byte [] buffer = new byte [65536];
            int count;
            while ((count = in.read (buffer)) > 0)
                this.file.write (buffer, 0, count);
        }
        item.size = this.file.getFilePointer () - item.offset;
    }


    /**
     * Add a sample compressed with FLAC, like Live stores the samples of a pack: the file is stored
     * as '&lt;path&gt;.flac' and marked as compressed, and the size of the original file is kept.
     * Live restores the original file when it installs the pack.
     *
     * @param path The path of the sample file relative to the root of the pack, the folders
     *            separated by '/'
     * @param wavFile The WAV file to compress
     * @throws IOException The file could not be read, compressed or written or the path exists
     *             already
     */
    public void addSample (final String path, final File wavFile) throws IOException
    {
        final byte [] flac = AudioFileUtils.compressToFLAC (new WavFileSampleData (wavFile));
        final Item item = this.createItem (path + FLAC_ENDING, false);
        item.offset = this.file.getFilePointer ();
        this.file.write (flac);
        item.size = flac.length;
        item.originalSize = wavFile.length ();
        item.isCompressed = true;
    }


    /**
     * Write the table of contents and close the pack file.
     *
     * @throws IOException The table of contents could not be written
     */
    @Override
    public void close () throws IOException
    {
        if (this.closed)
            return;
        this.closed = true;

        try
        {
            final long position = this.file.getFilePointer ();
            final AbletonBinaryEncoder encoder = new AbletonBinaryEncoder ();
            this.file.write (encoder.encode (VERSION_DEFINITIONS, new DecodedObject (TYPE_VERSION_INFO, Map.<String, Object> of (FIELD_MINIMAL_VERSION, MINIMAL_VERSION))));
            this.file.write (encoder.encode (CONTENT_DEFINITIONS, this.createContentInfo ()));

            this.file.seek (0);
            this.file.write (PACK_ID);
            this.file.write (ByteBuffer.allocate (8).order (ByteOrder.LITTLE_ENDIAN).putLong (position).array ());
        }
        finally
        {
            this.file.close ();
        }
    }


    /**
     * Create the object which describes the content of the pack.
     *
     * @return The object
     */
    private DecodedObject createContentInfo ()
    {
        final Map<String, Object> fields = new LinkedHashMap<> ();
        fields.put ("PackageType", Long.valueOf (PACKAGE_TYPE_PROJECT));
        fields.put ("OriginalName", this.root.name);
        fields.put ("Vendor", "");
        fields.put ("Product", "");
        fields.put ("ProductShortName", "");
        fields.put ("ProductIdString", "");
        fields.put ("PackageUniqueId", "");
        fields.put ("LocalName", "");
        fields.put ("LocalizedDescriptions", Collections.emptyList ());
        fields.put ("RootItem", this.createItemObject (this.root, true));
        fields.put ("Version", Long.valueOf (0));
        fields.put ("MajorVersion", Long.valueOf (1));
        fields.put ("Revision", Long.valueOf (0));
        fields.put ("OldName", "");
        fields.put ("InstallationState", Long.valueOf (0));
        fields.put ("IsUpdate", Boolean.FALSE);
        fields.put ("UpdatesAllDocuments", Boolean.FALSE);
        fields.put ("DependsOn", "");
        fields.put ("IsDead", Boolean.FALSE);
        return new DecodedObject (TYPE_CONTENT_INFO, fields);
    }


    /**
     * Create the object which describes a file or a folder and its children.
     *
     * @param item The file or folder
     * @param isRoot True if it is the root folder of the pack
     * @return The object
     */
    private DecodedObject createItemObject (final Item item, final boolean isRoot)
    {
        final List<DecodedObject> children = new ArrayList<> (item.children.size ());
        for (final Item child: item.children.values ())
            children.add (this.createItemObject (child, false));

        final Map<String, Object> fields = new LinkedHashMap<> ();
        fields.put (FIELD_NAME, item.name);
        fields.put (FIELD_MOD_DATE, Long.valueOf (this.modificationDate));
        fields.put (FIELD_CHILDREN, children);
        fields.put (FIELD_IS_DIR, Boolean.valueOf (item.isFolder));
        fields.put (FIELD_INSERT_VERSION_DIR, Boolean.valueOf (isRoot));
        fields.put (FIELD_OFFSET, Long.valueOf (item.offset));
        fields.put (FIELD_SIZE, Long.valueOf (item.size));
        fields.put (FIELD_ORIGINAL_SIZE, Long.valueOf (item.originalSize));
        fields.put (FIELD_IS_COMPRESSED, Boolean.valueOf (item.isCompressed));
        fields.put (FIELD_METADATA, Collections.emptyList ());
        fields.put (FIELD_METADATA_ONLY, Boolean.FALSE);
        return new DecodedObject (TYPE_ITEM, fields);
    }


    /**
     * Create the item of a path, including the folders which lead to it.
     *
     * @param path The path relative to the root of the pack, the folders separated by '/'
     * @param isFolder True to create a folder, false to create a file
     * @return The created item, an existing folder if a folder exists already at the path
     * @throws IOException The path is empty, leads through a file or a file exists already at the
     *             path
     */
    private Item createItem (final String path, final boolean isFolder) throws IOException
    {
        final String [] parts = path.split ("/");
        Item item = this.root;
        for (int i = 0; i < parts.length; i++)
        {
            final String name = parts[i];
            if (name.isEmpty () || ".".equals (name) || "..".equals (name))
                throw new IOException (Functions.getMessage ("IDS_ADV_PACK_INVALID_PATH", path));
            final boolean isLast = i == parts.length - 1;
            final Item existing = item.children.get (name);
            if (existing == null)
            {
                final Item child = new Item (name, !isLast || isFolder);
                item.children.put (name, child);
                item = child;
            }
            else
            {
                if (!existing.isFolder || isLast && !isFolder)
                    throw new IOException (Functions.getMessage ("IDS_ADV_PACK_PATH_EXISTS", path));
                item = existing;
            }
        }
        return item;
    }
}
