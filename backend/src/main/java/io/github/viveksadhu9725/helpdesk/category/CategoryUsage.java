package io.github.viveksadhu9725.helpdesk.category;

/**
 * Tells whether something still refers to a category. Declared here and implemented by the
 * {@code ticket} package, so that categories don't depend on tickets while tickets depend on
 * categories.
 */
public interface CategoryUsage {

	boolean isInUse(long categoryId);

}
