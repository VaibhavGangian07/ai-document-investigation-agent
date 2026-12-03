package com.northwind.investigator.retrieval;

import com.northwind.investigator.security.AccessScope;

/**
 * Retrieves the chunks most relevant to a query, limited to the caller's access scope.
 * The query is used exactly as given; it is never rewritten.
 */
public interface Retriever {

    RetrievalResult retrieve(String query, AccessScope scope, int topK);
}
