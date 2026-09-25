// Written by Jürgen Moßgraber - mossgrabers.de
// (c) 2019-2026
// Licensed under LGPLv3 - http://www.gnu.org/licenses/lgpl-3.0.txt

package de.mossgrabers.convertwithmoss.format.ableton;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import de.mossgrabers.convertwithmoss.format.ableton.AbletonBinaryDecoder.DecodedObject;


/**
 * Encodes objects into the binary format in which Ableton Live stores them, e.g. the table of
 * contents of a Live Pack. This is the counterpart of {@link AbletonBinaryDecoder}: a record
 * starts with the definitions of the types which its object uses - the names and the types of
 * their fields - followed by the values of the object. The definitions are written in the order in
 * which they are given, which allows to write them in the order in which Live writes them.
 *
 * @author Jürgen Moßgraber
 */
public class AbletonBinaryEncoder
{
    /** The type of a boolean field, stored in 1 byte. */
    public static final int      TYPE_BOOLEAN  = 0x10;
    /** The type of an unsigned integer field, stored in 4 bytes. */
    public static final int      TYPE_INTEGER  = 0x11;
    /** The type of a text field, stored as the number of characters followed by UTF-16. */
    public static final int      TYPE_STRING   = 0x14;
    /** The type of a signed integer field, stored in 8 bytes. */
    public static final int      TYPE_LONG     = 0x18;

    /** The version of the records which are written. */
    private static final int     VERSION       = 5;
    /** The number of fields which marks a generic type, e.g. a list, which holds objects of a type. */
    private static final int     GENERIC_TYPE  = 0xFFFFFFFF;


    /**
     * The definition of a field of a type.
     *
     * @param name The name of the field
     * @param primitive The identifier of the primitive type of the field or 0 if it holds an
     *            object or a list
     * @param typeName The name of the type of the field, empty for a primitive type
     */
    public record Field (String name, int primitive, String typeName)
    {
        /**
         * Create the definition of a field with a primitive type.
         *
         * @param name The name of the field
         * @param primitive The identifier of the primitive type
         * @return The definition
         */
        public static Field of (final String name, final int primitive)
        {
            return new Field (name, primitive, "");
        }


        /**
         * Create the definition of a field which holds an object or a list.
         *
         * @param name The name of the field
         * @param typeName The name of the type of the field
         * @return The definition
         */
        public static Field of (final String name, final String typeName)
        {
            return new Field (name, 0, typeName);
        }
    }


    /**
     * The definition of a type.
     *
     * @param name The name of the type
     * @param fields The fields of the type, null for a generic type (a list or a slot)
     */
    public record Type (String name, List<Field> fields)
    {
        /**
         * Create the definition of a generic type, e.g. a list, which holds objects of a type.
         *
         * @param name The name of the type
         * @return The definition
         */
        public static Type generic (final String name)
        {
            return new Type (name, null);
        }


        boolean isGeneric ()
        {
            return this.fields == null;
        }
    }


    private final ByteArrayOutputStream out          = new ByteArrayOutputStream ();
    private final Map<String, Type>     types        = new HashMap<> ();


    /**
     * Encode one record: the definitions of the types which its object uses and the object itself.
     * The values of the fields of the object are looked up by the names of the fields of its type:
     * a Boolean for a boolean field, a Long for an integer field, a String for a text field, a
     * decoded object for an object field and a list of decoded objects for a generic field.
     *
     * @param definitions The definitions of all types which the object uses, in the order in
     *            which they are written
     * @param object The object
     * @return The record
     * @throws IOException A type or a value is missing or does not match its definition
     */
    public byte [] encode (final List<Type> definitions, final DecodedObject object) throws IOException
    {
        this.out.reset ();
        this.types.clear ();
        for (final Type type: definitions)
            this.types.put (type.name (), type);

        this.writeInt (AbletonBinaryDecoder.RECORD_ID);
        this.out.write (VERSION);
        this.writeInt (0);
        this.writeTypeReference (0, object.type ());

        this.writeInt (definitions.size ());
        for (final Type type: definitions)
        {
            this.writeTypeReference (0, type.name ());
            if (type.isGeneric ())
            {
                this.writeInt (GENERIC_TYPE);
                continue;
            }
            this.writeInt (type.fields ().size ());
            for (final Field field: type.fields ())
            {
                this.writeText (field.name ());
                this.writeTypeReference (field.primitive (), field.typeName ());
            }
        }

        this.writeObject (object);
        return this.out.toByteArray ();
    }


    /**
     * Write the fields of an object in the order of the definition of its type.
     *
     * @param object The object
     * @throws IOException The type of the object is not defined or a value is missing
     */
    private void writeObject (final DecodedObject object) throws IOException
    {
        final Type type = this.types.get (object.type ());
        if (type == null || type.isGeneric ())
            throw new IOException ("Undefined type: " + object.type ());
        for (final Field field: type.fields ())
        {
            final Object value = object.fields ().get (field.name ());
            if (value == null)
                throw new IOException ("Missing value: " + object.type () + "." + field.name ());
            this.writeValue (field, value);
        }
    }


    /**
     * Write one value.
     *
     * @param field The definition of the field which holds the value
     * @param value The value
     * @throws IOException The value does not match the type of the field
     */
    private void writeValue (final Field field, final Object value) throws IOException
    {
        switch (field.primitive ())
        {
            case TYPE_BOOLEAN:
                this.out.write (asBoolean (field, value) ? 1 : 0);
                return;
            case TYPE_INTEGER:
                this.writeInt ((int) asLong (field, value));
                return;
            case TYPE_STRING:
                if (!(value instanceof final String text))
                    throw new IOException ("Not a text: " + field.name ());
                this.writeText (text);
                return;
            case TYPE_LONG:
                this.writeLong (asLong (field, value));
                return;
            default:
                break;
        }

        final Type type = this.types.get (field.typeName ());
        if (type == null)
            throw new IOException ("Undefined type: " + field.typeName ());
        if (!type.isGeneric ())
        {
            if (!(value instanceof final DecodedObject object))
                throw new IOException ("Not an object: " + field.name ());
            this.writeObject (object);
            return;
        }

        // A list: each element names its type and carries an index, the end is an empty name
        if (!(value instanceof final List<?> elements))
            throw new IOException ("Not a list: " + field.name ());
        this.writeInt (elements.size ());
        for (int i = 0; i < elements.size (); i++)
        {
            if (!(elements.get (i) instanceof final DecodedObject element))
                throw new IOException ("Not an object: " + field.name ());
            this.writeTypeReference (0, element.type ());
            this.writeInt (i);
            this.writeObject (element);
        }
        this.writeTypeReference (0, "");
    }


    private static boolean asBoolean (final Field field, final Object value) throws IOException
    {
        if (value instanceof final Boolean bool)
            return bool.booleanValue ();
        throw new IOException ("Not a boolean: " + field.name ());
    }


    private static long asLong (final Field field, final Object value) throws IOException
    {
        if (value instanceof final Number number)
            return number.longValue ();
        throw new IOException ("Not a number: " + field.name ());
    }


    /**
     * Write a reference to a type: the identifier of a primitive type or 0 followed by the name of
     * the type.
     *
     * @param primitive The identifier of the primitive type or 0 for a named type
     * @param name The name of the type, empty to mark the end of a list
     * @throws IOException The name is too long
     */
    private void writeTypeReference (final int primitive, final String name) throws IOException
    {
        if (primitive != 0)
        {
            this.out.write (primitive);
            return;
        }
        final byte [] bytes = name.getBytes (StandardCharsets.US_ASCII);
        if (bytes.length > 255)
            throw new IOException ("Type name too long: " + name);
        this.out.write (0);
        this.out.write (bytes.length);
        this.out.write (bytes, 0, bytes.length);
    }


    /**
     * Write a text: the number of characters followed by the characters in UTF-16.
     *
     * @param text The text
     */
    private void writeText (final String text)
    {
        final byte [] bytes = text.getBytes (StandardCharsets.UTF_16LE);
        this.writeInt (bytes.length / 2);
        this.out.write (bytes, 0, bytes.length);
    }


    private void writeInt (final int value)
    {
        this.out.write (ByteBuffer.allocate (4).order (ByteOrder.LITTLE_ENDIAN).putInt (value).array (), 0, 4);
    }


    private void writeLong (final long value)
    {
        this.out.write (ByteBuffer.allocate (8).order (ByteOrder.LITTLE_ENDIAN).putLong (value).array (), 0, 8);
    }
}
