package net.idea.restnet.db.aalocal;

import java.sql.Connection;
import java.sql.ResultSet;
import java.util.logging.Level;

import org.restlet.Context;
import org.restlet.security.SecretVerifier;

import net.idea.modbcum.p.QueryExecutor;
import net.idea.restnet.db.DBConnection;
import net.idea.restnet.db.aalocal.user.AbstractAuth;
import net.idea.restnet.db.aalocal.user.UserAuth;

public class DBVerifier<Q extends AbstractAuth> extends SecretVerifier {
	protected Context context;
	protected String config;
	protected QueryExecutor<AbstractAuth> executor = new QueryExecutor<AbstractAuth>(true);
	protected AbstractAuth query;
	

	public DBVerifier(Context context, AbstractAuth query) {
		this(context, null, null, query);
	}

	
	public DBVerifier(Context context, String configfile, String dbName, AbstractAuth query) {
		super();
		this.context = context;
		this.config = configfile;
		this.query = query == null ? new UserAuth() : query;
		this.query.setDatabaseName(dbName);
		// the connection is owned by verify()'s try/finally, not the executor
		executor.setCloseConnection(false);
	}

	protected boolean processQueryResult(String identifier) {
		return identifier != null;
	}
	/**
	 * A single verifier instance is shared across request threads by Restlet,
	 * and this method mutates the shared {@link #query} and {@link #executor}.
	 * It must therefore be synchronized: without it two concurrent logins can
	 * cross-contaminate identifier/secret and connection, which for an auth
	 * component is a correctness/security bug (the sibling
	 * {@code DbEnroller.enrole()} is synchronized for the same reason).
	 */
	@Override
	public synchronized boolean verify(String identifier, char[] inputSecret) {
		if (inputSecret == null)
			return false;
		query.setFieldname(identifier);
		query.setValue(new String(inputSecret));
		int maxRetry = 3;
		for (int i = 0; i < maxRetry; i++) {
			Connection c = null;
			ResultSet rs = null;
			try {
				DBConnection dbc = new DBConnection(context, getConfigFile());
				c = dbc.getConnection();
				executor.setConnection(c);
				rs = executor.process(query);
				boolean ok = false;
				if (rs.next())
					ok = processQueryResult(query.getObject(rs));
				return ok;
			} catch (Exception x) {
				Context.getCurrentLogger().log(Level.WARNING, "Authentication query failed", x);
			} finally {
				// executor does not own the connection (see constructor):
				// release its statement/result set deterministically, detach
				// it, then return the connection to the pool.
				try {
					executor.closeResults(rs);
				} catch (Exception x) {
				}
				try {
					executor.setConnection(null);
				} catch (Exception x) {
				}
				try {
					if (c != null)
						c.close();
				} catch (Exception x) {
				}
			}
		}
		return false;
	}

	/**
	 * Override to set the proper config
	 * 
	 * @return
	 */
	protected String getConfigFile() {
		return config;
	}

}
