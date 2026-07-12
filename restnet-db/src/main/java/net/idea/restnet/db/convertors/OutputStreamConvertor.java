package net.idea.restnet.db.convertors;

import java.io.IOException;
import java.io.OutputStream;

import net.idea.modbcum.i.IQueryRetrieval;
import net.idea.modbcum.i.exceptions.NotFoundException;
import net.idea.modbcum.r.QueryReporter;

import org.restlet.Context;
import org.restlet.data.MediaType;
import org.restlet.representation.OutputRepresentation;
import org.restlet.representation.Representation;


public class OutputStreamConvertor<T, Q extends IQueryRetrieval<T>> extends
	QueryRepresentationConvertor<T, Q, OutputStream> {

    /**
	 * 
	 */
    private static final long serialVersionUID = -7974532412944774457L;

    public OutputStreamConvertor(QueryReporter<T, Q, OutputStream> reporter, MediaType mediaType) {
	this(reporter, mediaType, null);
    }

    public OutputStreamConvertor(QueryReporter<T, Q, OutputStream> reporter, MediaType mediaType, String fileNamePrefix) {
	super(reporter, mediaType, fileNamePrefix);
    }

    public Representation process(final Q query) throws Exception {
	OutputRepresentation rep = new OutputRepresentation(mediaType) {
	    @Override
	    public void write(OutputStream stream) throws IOException {

		try {

		    getReporter().setOutput(stream);
		    getReporter().process(query);
		    // writer.flush();
		    // stream.flush();
		} catch (NotFoundException x) {
		    ;
		} catch (Exception x) {
		    Throwable ex = x;
		    while (ex != null) {
			if (ex instanceof IOException)
			    throw (IOException) ex;
			ex = ex.getCause();
		    }
		    Context.getCurrentLogger().warning(x.getMessage() == null ? x.toString() : x.getMessage());

		} finally {

		    try {
			if (stream != null)
			    stream.flush();
		    } catch (Exception x) {
			x.printStackTrace();
		    }
		    try {
			getReporter().close();
		    } catch (Exception x) {
			x.printStackTrace();
		    }
		}
	    }

	    @Override
	    public void release() {
		// Safety net: if the entity is discarded without write() ever running
		// (client gone before streaming, HEAD, 304, ...), the checked-out
		// connection would otherwise never be returned to the pool. close()
		// is idempotent, so a normal write() having already closed it is fine.
		try {
		    if (getReporter() != null)
			getReporter().close();
		} catch (Exception x) {
		} finally {
		    try {
			setReporter(null);
		    } catch (Exception x) {
		    }
		    super.release();
		}
	    }
	};
	setDisposition(rep);
	return rep;
    };

}
